# Подробный разбор стабилизации и сглаживания кистей в Compose-версии VibeToon

> Ветка: `arena/8dfd8ba2-vibetoonpcport` (от `main` / `2a91d55`)  
> Область анализа: **только Compose Desktop (Kotlin)**.

---

## 1. Общая архитектура входной цепочки штриха

В Compose-версии сглаживание не сосредоточено в одном классе. Вся цепочка обработки координат пера (на потоке **EDT**) выглядит так:

```text
Сырой сэмпл пера (rawX, rawY, pressure, tilt)
  │
  ▼
[1] StrokeStabilizer        (EMA-фильтр координат + warmup + finish catch-up)
  │
  ▼
[2] StrokeEngine            (интерполяция дуг OFF / SOFT / STRONG + хвост Taper)
  │
  ▼
[3] inputPipeline (ring)    (очередь в фоновый поток рендера / D3D11)
```

Ключевые файлы:

| Файл | Назначение |
| --- | --- |
| `compose/desktop/src/main/kotlin/com/vibetoon/desktop/StrokeStabilizer.kt` | Безаллокационный EMA-стабилизатор координат пера |
| `compose/desktop/src/main/kotlin/com/vibetoon/desktop/StrokeInputSmoothing.kt` | Модель бюджета задержки (`StrokeInputPlan`), расчёт вклада звеньев, троттлинг лога (`InputPlanLogThrottle`) |
| `compose/desktop/src/main/kotlin/com/vibetoon/desktop/RendererPreview.kt` | Точка входа событий `DOWN` / `MOVE` / `UP` / `CANCEL`, вызов стабилизатора и `StrokeEngine` |
| `compose/desktop/src/main/kotlin/com/vibetoon/desktop/StrokeEngine.kt` | Следующее звено: интерполяция и придержанный хвост `Taper` |
| `compose/desktop/src/main/kotlin/com/vibetoon/desktop/BrushPreset.kt` | Поля пресета `stabilizer`, `stabilizerStrength`, `interpolation` и их сериализация |
| `compose/desktop/src/main/kotlin/com/vibetoon/desktop/BrushLabPanel.kt` | UI-чипы и слайдер силы стабилизатора |
| `compose/desktop/src/main/kotlin/com/vibetoon/desktop/Main.kt` | Связка состояния Compose (`stabilizerEnabled`, `smoothingAmount`, `strokeInterpolation`) с `RendererPreview` |
| `compose/desktop/src/test/kotlin/com/vibetoon/desktop/StrokeInputSmoothingTest.kt` | Юнит-тесты честного `Off`, отсутствия рывка и бюджета задержки |
| `compose/desktop/src/test/kotlin/com/vibetoon/desktop/InputPlanLogThrottleTest.kt` | Юнит-тесты троттлинга журнала режима ввода |

---

## 2. Как работает `StrokeStabilizer.kt`

Класс `internal class StrokeStabilizer` спроектирован под стилусы с частотой опроса до **1000 Гц**, поэтому:

- работает **только на EDT**;
- **не аллоцирует** `Pair` в горячем пути — результат пишется в поля `outX` и `outY`;
- методы `begin`, `filterMove`, `finish` оставлены как обёртки над `beginPoint`, `filterPoint`, `finishPoint` исключительно для читаемых тестов.

### 2.1. Внутреннее состояние и константы

```kotlin
var outX = 0f
    private set
var outY = 0f
    private set

private var active = false
private var smoothX = 0f
private var smoothY = 0f
private var warmup = 0

companion object {
    /** Сколько первых сэмплов фильтр разгоняется до целевого веса. */
    const val WARMUP_SAMPLES = 8
    /** Сколько шагов даётся на «докрутку» хвоста к точке пера при завершении штриха. */
    const val CATCHUP_STEPS = 4
    private const val MIN_CATCHUP_ALPHA = 0.25f
    private const val MAX_CATCHUP_ALPHA = 0.9f
}
```

### 2.2. Сброс: `reset()`

```kotlin
fun reset() {
    active = false
    smoothX = 0f
    smoothY = 0f
    warmup = 0
    outX = 0f
    outY = 0f
}
```

Вызывается при `PenPhase.CANCEL` и при явном выключении стабилизатора в `RendererPreview.setStabilizer(false, ...)`.

### 2.3. Старт штриха: `beginPoint(x, y)`

Первая точка касания проходит **без какой-либо фильтрации** — штрих начинается ровно под пером:

```kotlin
fun beginPoint(x: Float, y: Float) {
    outX = x
    outY = y
    if (!x.isFinite() || !y.isFinite()) {
        active = false
        return
    }
    active = true
    smoothX = x
    smoothY = y
    warmup = 0
}
```

Если пришла невалидная координата (`NaN` / `Infinity`), `active` сбрасывается в `false`, чтобы не отравить `smoothX`/`smoothY`.

### 2.4. Честный режим Off: `passthrough(x, y)`

```kotlin
fun passthrough(x: Float, y: Float) {
    outX = x
    outY = y
    if (!x.isFinite() || !y.isFinite()) return
    smoothX = x
    smoothY = y
}
```

Зачем здесь обновляются `smoothX`/`smoothY`?
- `outX`/`outY` отдаются **побитово как есть** (нулевая задержка, нет EMA, нет разгона).
- `warmup` **не инкрементируется**.
- При включении стабилизатора **посреди штриха** `smoothX`/`smoothY` уже стоят на текущем положении пера, поэтому нет резкого прыжка из старой точки касания.

### 2.5. Основной фильтр движения: `filterPoint(x, y, enabled, strength)`

```kotlin
fun filterPoint(x: Float, y: Float, enabled: Boolean, strength: Float = 0.65f) {
    if (!x.isFinite() || !y.isFinite()) {
        outX = x
        outY = y
        return
    }
    if (!active) {
        beginPoint(x, y)
        return
    }
    if (!enabled || !strength.isFinite() || strength <= 0.01f) {
        smoothX = x
        smoothY = y
        outX = x
        outY = y
        return
    }
    val clamped = strength.coerceIn(0f, 0.92f)
    val target = (1f - clamped).coerceIn(0.08f, 1f)
    // Разгон: alpha = 1 - (1 - target) * k / (k + 2). При k = 1 фильтр почти прозрачен,
    // к k = 8 вес выходит на целевой — штрих не «догоняет» перо рывком.
    warmup++
    val ramp = warmup.toFloat() / (warmup + 2f)
    val alpha = (1f - (1f - target) * ramp).coerceIn(0.08f, 1f)
    val nx = smoothX + (x - smoothX) * alpha
    val ny = smoothY + (y - smoothY) * alpha
    if (!nx.isFinite() || !ny.isFinite()) {
        outX = x
        outY = y
        return
    }
    smoothX = nx
    smoothY = ny
    outX = nx
    outY = ny
}
```

#### Математика формулы EMA + разгона

1. Сила `strength` зажимается в `[0f, 0.92f]` (чтобы `alpha` не уходил ниже `0.08f` и перо не «застывало»).
2. Целевой коэффициент сглаживания:
   $$
   \text{target} = 1 - \text{clamped} \in [0.08,\ 1.0]
   $$
3. Коэффициент разгона на шаге $k = \text{warmup}$:
   $$
   \text{ramp}(k) = \frac{k}{k + 2}
   $$
4. Итоговый коэффициент:
   $$
   \alpha(k) = 1 - (1 - \text{target}) \cdot \frac{k}{k + 2}
   $$
   - при $k = 1$: $\text{ramp} = 1/3$, фильтр пропускает большую часть движения;
   - при $k = 8$: $\text{ramp} = 0.8$, вес плавно приближается к `target`;
   - при $k \to \infty$: $\alpha \to \text{target}$.
5. Обновление координаты:
   $$
   x_{\text{new}} = x_{\text{smooth}} + (x_{\text{raw}} - x_{\text{smooth}}) \cdot \alpha
   $$
   Поскольку $\alpha \in [0.08, 1.0]$, новая точка **всегда лежит на отрезке** между предыдущей сглаженной и текущей сырой точкой — мазок никогда не «перелетает» и не заворачивает.

### 2.6. Завершение штриха (докрутка хвоста): `finishPoint(x, y, enabled, strength)`

```kotlin
fun finishPoint(x: Float, y: Float, enabled: Boolean, strength: Float = 0.65f) {
    if (!active || !x.isFinite() || !y.isFinite() || !enabled || !strength.isFinite() || strength <= 0.01f) {
        outX = x
        outY = y
        return
    }
    var wx = smoothX
    var wy = smoothY
    var alpha = (strength * 0.5f).coerceIn(MIN_CATCHUP_ALPHA, MAX_CATCHUP_ALPHA)
    for (step in 0 until CATCHUP_STEPS) {
        wx += (x - wx) * alpha
        wy += (y - wy) * alpha
        if (step == CATCHUP_STEPS - 1) break
        if (kotlin.math.hypot(x - wx, y - wy) < 0.5f) break
        alpha = (alpha * 1.6f).coerceAtMost(MAX_CATCHUP_ALPHA)
    }
    if (!wx.isFinite() || !wy.isFinite()) {
        outX = x
        outY = y
        return
    }
    smoothX = wx
    smoothY = wy
    outX = wx
    outY = wy
}
```

Почему так:
- одиночный шаг EMA при сильном стабилизаторе оставлял бы заметный недорисованный хвост при отпускании пера;
- здесь остаток пути выбирается за **до 4 шагов** (`CATCHUP_STEPS = 4`) с экспоненциально растущим `alpha` (множитель `1.6f`, потолок `0.9f`);
- если расстояние до точки пера уже меньше `0.5 px`, цикл завершается досрочно.

---

## 3. Как `RendererPreview.kt` управляет стабилизатором

### 3.1. Проверка активности и сеттер

```kotlin
internal fun setStabilizer(enabled: Boolean, strength: Float) {
    check(SwingUtilities.isEventDispatchThread())
    stabilizerEnabled = enabled
    if (strength.isFinite()) stabilizerStrength = strength.coerceIn(0f, 1f)
    // Off обязан быть честным: ни состояния EMA, ни разгона с прошлого штриха.
    if (!enabled) stabilizer.reset()
    publishStrokeInputPlan()
}

private fun stabilizerActive(): Boolean =
    stabilizerEnabled && stabilizerStrength.isFinite() &&
        stabilizerStrength > StrokeInputSmoothing.MIN_STRENGTH
```

Порог `StrokeInputSmoothing.MIN_STRENGTH` равен `0.01f`. Всё, что ниже или равно `0.01f`, трактуется как выключенный EMA.

### 3.2. Маршрутизация событий в `queueInput(phase, rawX, rawY)`

```kotlin
when (phase) {
    PenPhase.DOWN -> {
        flushStrokeInputPlanLog()
        stabilizer.beginPoint(rawX, rawY)
        strokeEngine.begin(stabilizer.outX, stabilizer.outY, lastPressure)
        if (strokeEngine.count == 0) {
            inputPipeline.push(
                PenPhase.DOWN,
                rawX.coerceIn(-1_000_000f, 1_000_000f),
                rawY.coerceIn(-1_000_000f, 1_000_000f),
                lastPressure,
                lastTiltX,
                lastTiltY,
                brushRadius,
            )
        } else {
            drainStrokeEngine(PenPhase.DOWN)
        }
    }
    PenPhase.MOVE -> {
        if (stabilizerActive()) {
            stabilizer.filterPoint(rawX, rawY, true, stabilizerStrength)
        } else {
            stabilizer.passthrough(rawX, rawY)
        }
        strokeEngine.move(stabilizer.outX, stabilizer.outY, lastPressure)
        drainStrokeEngine(PenPhase.MOVE)
    }
    PenPhase.UP -> {
        if (stabilizerActive()) {
            stabilizer.finishPoint(rawX, rawY, true, stabilizerStrength)
        } else {
            stabilizer.passthrough(rawX, rawY)
        }
        strokeEngine.end(stabilizer.outX, stabilizer.outY, lastPressure)
        drainStrokeEngine(PenPhase.MOVE)
        inputPipeline.push(
            PenPhase.UP,
            rawX.coerceIn(-1_000_000f, 1_000_000f),
            rawY.coerceIn(-1_000_000f, 1_000_000f),
            lastPressure,
            lastTiltX,
            lastTiltY,
            brushRadius,
        )
    }
    PenPhase.CANCEL -> {
        strokeEngine.reset()
        stabilizer.reset()
        inputPipeline.push(PenPhase.CANCEL, ...)
    }
}
```

Важный нюанс на `PenPhase.UP`:
- В `strokeEngine.end(...)` передаётся **сглаженная** финальная точка (`stabilizer.outX`, `stabilizer.outY`).
- В `inputPipeline.push(PenPhase.UP, ...)` передаётся **сырая** точка `(rawX, rawY)`, ограниченная в `[-1_000_000f, 1_000_000f]`. `UP` терминален и сохраняется даже при переполнении очереди.

---

## 4. Бюджет задержки (`StrokeInputSmoothing.kt`)

Если пользователь выключил стабилизатор (`Off`), он всё равно может чувствовать запаздывание из-за двух других звеньев в `StrokeEngine`:
1. **`INTERPOLATION`** — достройка дуг (`OFF`, `SOFT`, `STRONG`).
2. **`TAPER_TAIL`** — придержанный хвост пути ради выходного `Taper`.

Поэтому `StrokeInputPlan` явно раскладывает входную цепочку:

| Звено | Условие активности | Вклад в `addedLatencyPx` |
| --- | --- | --- |
| `StrokeInputStage.EMA` | `stabilizer && strength.isFinite() && strength > 0.01f` | `24f * strength.coerceIn(0f, 1f)` px |
| `StrokeInputStage.INTERPOLATION` | `interpolation != StrokeInterpolation.OFF` | `SOFT = 0.75f` px, `STRONG = 1.5f` px |
| `StrokeInputStage.TAPER_TAIL` | `taper.enabled && taper.strength > 0f && taper.exitLength > 0f` | `taper.exitLength.coerceIn(0f, MAX_LENGTH)` px |

Инвариант:
```kotlin
val raw: Boolean
    get() = !ema && interpolation == StrokeInterpolation.OFF && retentionPx <= 0.01f
```
То есть `raw == true` только тогда, когда выключены **все три** звена, и тогда `addedLatencyPx == 0f`.

### Троттлинг логов (`InputPlanLogThrottle`)

Строка `[input] ввод: ...` пишется:
- **только по смене текстового ключа** `plan.describe()` (проценты и пиксели целые, поэтому дрожание `Float` не спамит лог);
- не чаще одного раза в `DEFAULT_INTERVAL_NANOS = 150_000_000L` (150 мс, ~6 строк/сек);
- если интервал ещё не прошёл, ключ кладётся в `pendingKey` и **один раз досылается** в начале следующего штриха через `flushStrokeInputPlanLog()`.

---

## 5. Правило 5 проверок для Compose-стабилизатора

| № | Проверка | Что проверяется в Compose-коде |
| --- | --- | --- |
| 1 | **Конечность чисел и клампы** | `isFinite()` на `x`, `y`, `strength`, `nx`, `ny`, `wx`, `wy`; `strength` клампится в `[0, 0.92]` в EMA и `[0, 1]` в плане. |
| 2 | **Честный `Off` / `raw`** | При `Off` (или `strength <= 0.01f`) вызывается `passthrough`, вклад EMA строго `0f`, `warmup` не копится, `setStabilizer(false)` вызывает `reset()`. В `StrokeInputPlan` честно видны `дуги` и `хвост Taper`. |
| 3 | **Старт без задержки и рывка** | `beginPoint` отдаёт точку касания без фильтрации; первые сэмплы проходят через `ramp = warmup / (warmup + 2)`. |
| 4 | **Завершение без недорисованного хвоста** | `finishPoint` делает до `CATCHUP_STEPS = 4` шагов с `alpha <= 0.9f` и ранним выходом при дистанции `< 0.5 px`. |
| 5 | **Отмена и отсутствие утечек/аллокаций** | `CANCEL` вызывает `strokeEngine.reset()` + `stabilizer.reset()`. На горячем пути 1000 Гц нет аллокаций (`outX`/`outY`), а лог троттлится до 1 записи на смену режима / 150 мс. |
