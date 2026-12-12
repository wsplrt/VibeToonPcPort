#pragma once

#include <QHash>
#include <QString>
#include <QVector>

#include <optional>
#include <tuple>

namespace vt {

/** Где действует комбинация. Порядок важен: конкретный контекст перекрывает глобальный. */
enum class ShortcutContext { Global, Canvas, Timeline };

QString contextTitle(ShortcutContext context);

/**
 * Комбинация клавиш в раскладко-независимом виде.
 *
 * `key` хранится в кодах AWT (`VK_Z` == 90), как в JSON-профиле Compose-версии, а не в
 * `Qt::Key` — иначе один и тот же `shortcuts.json` не читался бы обеими оболочками.
 * Буквы и цифры в Qt и AWT совпадают, служебные клавиши переводятся таблицей.
 */
struct KeyChord {
    int key = 0;
    bool ctrl = false;
    bool shift = false;
    bool alt = false;

    bool operator==(const KeyChord& other) const;
    bool operator!=(const KeyChord& other) const { return !(*this == other); }

    /** Канонический токен профиля: `ctrl+shift+90`. */
    QString token() const;
    /** Человеческий вид: `Ctrl+Shift+Z`. */
    QString display() const;

    /** Разбирает токен профиля; nullptr — мусор (в том числе `ctrl+`). */
    static std::optional<KeyChord> parse(const QString& token);
};

/** Перевод `Qt::Key` ↔ код AWT. Неизвестная клавиша — 0. */
int qtKeyToVk(int qtKey);
int vkToQtKey(int vk);

struct ShortcutAction {
    QString id;
    QString title;
    ShortcutContext context = ShortcutContext::Global;
    QVector<KeyChord> defaults;
    /** Разрешено ли действие, когда фокус в текстовом поле (отмена/сохранение и т.п.). */
    bool worksInText = false;
};

/**
 * Реестр горячих клавиш Qt-оболочки — паритет с `ShortcutSystem.kt`.
 *
 * Правила те же, что в Compose-версии:
 *   * одна комбинация принадлежит одному действию; `assign` забирает её у прежнего
 *     владельца и запоминает это, чтобы `reset` вернул клавишу назад;
 *   * `resolve` учитывает контекст (конкретный перекрывает глобальный), ввод текста
 *     (только `worksInText`) и открытый попап/диалог (только глобальные действия);
 *   * пустой или битый профиль не обнуляет привязки;
 *   * сохранение атомарное (`QSaveFile`), иначе падение посреди записи оставляло
 *     обрезанный JSON и «все хоткеи слетели».
 */
class ShortcutMap {
public:
    ShortcutMap();

    const QVector<ShortcutAction>& actions() const { return m_actions; }
    const ShortcutAction* action(const QString& id) const;
    QVector<KeyChord> chords(const QString& id) const;
    bool isCustomized(const QString& id) const;
    /** Есть ли хоть одна привязка с этой клавишей (нужно матчеру для автоповтора). */
    bool hasBindingForKey(int vk) const;

    /**
     * Назначает комбинации действию. true — у кого-то комбинация отобрана.
     *
     * Параметр называется `bindings`, а не `chords`: имя `chords` скрывает одноимённый метод,
     * и `chords(id)` внутри перестаёт быть вызовом (MSVC C2064).
     */
    bool assign(const QString& id, const QVector<KeyChord>& bindings);
    void reset(const QString& id);
    void resetAll();

    /** Действие для нажатия или пустая строка. */
    QString actionFor(const KeyChord& chord, bool inTextField, bool popupOpen, bool timelineActive) const;

    /** Перекрытые комбинации: (комбинация, выигравшее действие, недостижимое действие). */
    QVector<std::tuple<KeyChord, QString, QString>> shadowed() const;

    /** Строка для лога/окна: сколько действий, перенастроек и конфликтов. */
    QString summary() const;

    QString toJson() const;
    /** Применяет профиль; возвращает число привязок (0 — профиль не тронул карту). */
    int loadJson(const QString& text);

    bool save(const QString& path) const;
    int load(const QString& path);

    /** Путь профиля: `%USERPROFILE%/.vibetoon/shortcuts.json`, общий с Compose-версией. */
    static QString defaultProfilePath();

private:
    QVector<ShortcutAction> m_actions;
    QHash<QString, QVector<KeyChord>> m_overrides;
    QHash<QString, QVector<KeyChord>> m_removedBy;

    void restoreTakenChords();
};

}  // namespace vt
