#include "ShortcutMap.h"

#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QRegularExpression>
#include <QSaveFile>
#include <QStandardPaths>
#include <QStringList>
#include <QtCore/qnamespace.h>

#include <algorithm>
#include <utility>

namespace vt {
namespace {

/**
 * Служебные клавиши: AWT-код ↔ Qt::Key.
 *
 * В профиле лежат AWT-коды (так их пишет Compose-версия), а в Qt нажатие приходит как
 * `Qt::Key`. Буквы, цифры, Space и Escape совпадают, остальное переводим таблицей —
 * иначе один `shortcuts.json` не читался бы обеими оболочками.
 */
struct VkPair {
    int vk;
    int qt;
};

constexpr VkPair kSpecialKeys[] = {
    {8, 0x01000003},      // Backspace
    {9, 0x01000001},      // Tab
    {13, 0x01000004},     // Enter (Return)
    {13, 0x01000005},     // Enter (keypad)
    {27, 0x01000000},     // Escape
    {33, 0x01000016},     // PageUp
    {34, 0x01000017},     // PageDown
    {35, 0x01000011},     // End
    {36, 0x01000010},     // Home
    {37, 0x01000012},     // Left
    {38, 0x01000013},     // Up
    {39, 0x01000014},     // Right
    {40, 0x01000015},     // Down
    {44, 44},             // Comma
    {45, 45},             // Minus
    {46, 0x01000007},     // Delete
    {61, 61},             // Equals
    {109, 45},            // Keypad minus
    {112, 0x01000030},    // F1 (дальше F2..F12 идут подряд в обоих API)
    {127, 0x01000007},    // Delete (AWT VK_DELETE альтернативный код)
    {219, 91},            // [
    {220, 92},            // backslash
    {221, 93},            // ]
    {521, 43},            // AWT VK_PLUS (keypad)
    // [Блок 5] Windows-код цифровой клавиши `+` (VK_ADD). Профиль использует его для
    // «Приблизить» наравне с `=`, поэтому переводим в тот же Qt::Key_Plus: иначе привязка
    // молча выпадала бы (матчер Krita работает с Qt::Key, а не с кодами AWT).
    {107, 43},            // Keypad plus
};

/** Имена служебных клавиш для человеческого вида (`display`). */
QString vkName(int vk) {
    switch (vk) {
        case 8: return QStringLiteral("Backspace");
        case 9: return QStringLiteral("Tab");
        case 13: return QStringLiteral("Enter");
        case 27: return QStringLiteral("Esc");
        case 32: return QStringLiteral("Space");
        case 33: return QStringLiteral("PageUp");
        case 34: return QStringLiteral("PageDown");
        case 35: return QStringLiteral("End");
        case 36: return QStringLiteral("Home");
        case 37: return QStringLiteral("←");
        case 38: return QStringLiteral("↑");
        case 39: return QStringLiteral("→");
        case 40: return QStringLiteral("↓");
        case 44: return QStringLiteral(",");
        case 45: return QStringLiteral("-");
        case 46: return QStringLiteral("Delete");
        case 61: return QStringLiteral("=");
        case 219: return QStringLiteral("[");
        case 221: return QStringLiteral("]");
        default: break;
    }
    if (vk >= 112 && vk <= 123) return QStringLiteral("F%1").arg(vk - 111);
    if (vk >= 48 && vk <= 57) return QString(QChar('0' + (vk - 48)));
    if (vk >= 65 && vk <= 90) return QString(QChar('A' + (vk - 65)));
    return QStringLiteral("Key%1").arg(vk);
}

ShortcutAction make(const QString& id, const QString& title, ShortcutContext context,
                    QVector<KeyChord> defaults, bool worksInText = false) {
    ShortcutAction action;
    action.id = id;
    action.title = title;
    action.context = context;
    action.defaults = std::move(defaults);
    action.worksInText = worksInText;
    return action;
}

KeyChord chord(int vk, bool ctrl = false, bool shift = false, bool alt = false) {
    KeyChord c;
    c.key = vk;
    c.ctrl = ctrl;
    c.shift = shift;
    c.alt = alt;
    return c;
}

}  // namespace

QString contextTitle(ShortcutContext context) {
    switch (context) {
        case ShortcutContext::Global: return QStringLiteral("Глобальные");
        case ShortcutContext::Canvas: return QStringLiteral("Холст");
        case ShortcutContext::Timeline: return QStringLiteral("Таймлайн");
    }
    return {};
}

bool KeyChord::operator==(const KeyChord& other) const {
    return key == other.key && ctrl == other.ctrl && shift == other.shift && alt == other.alt;
}

QString KeyChord::token() const {
    QString text;
    if (ctrl) text += QStringLiteral("ctrl+");
    if (alt) text += QStringLiteral("alt+");
    if (shift) text += QStringLiteral("shift+");
    text += QString::number(key);
    return text;
}

QString KeyChord::display() const {
    QString text;
    if (ctrl) text += QStringLiteral("Ctrl+");
    if (alt) text += QStringLiteral("Alt+");
    if (shift) text += QStringLiteral("Shift+");
    text += vkName(key);
    return text;
}

std::optional<KeyChord> KeyChord::parse(const QString& token) {
    QStringList parts;
    for (const QString& part : token.trimmed().toLower().split(QLatin1Char('+'), Qt::SkipEmptyParts)) {
        parts << part;
    }
    if (parts.isEmpty()) return std::nullopt;
    bool ok = false;
    const int code = parts.last().toInt(&ok);
    if (!ok || code <= 0) return std::nullopt;
    KeyChord result;
    result.key = code;
    for (int i = 0; i + 1 < parts.size(); ++i) {
        if (parts[i] == QLatin1String("ctrl")) result.ctrl = true;
        else if (parts[i] == QLatin1String("shift")) result.shift = true;
        else if (parts[i] == QLatin1String("alt")) result.alt = true;
    }
    return result;
}

int qtKeyToVk(int qtKey) {
    if (qtKey >= 'A' && qtKey <= 'Z') return qtKey;
    if (qtKey >= '0' && qtKey <= '9') return qtKey;
    if (qtKey == Qt::Key_Space) return 32;
    // `+` и `-` приходят как Qt::Key_Plus/Key_Minus и с Shift, и с цифровой клавиатуры.
    // Приводим их к «базовой» клавише (`=` / `-`), как это делает AWT: иначе Shift+= давал
    // бы код 43 и не совпадал с комбинацией «Shift+=» из профиля.
    if (qtKey == Qt::Key_Plus) return 61;
    if (qtKey == Qt::Key_Minus) return 45;
    if (qtKey >= Qt::Key_F1 && qtKey <= Qt::Key_F12) return 112 + (qtKey - Qt::Key_F1);
    if (qtKey >= Qt::Key_F13 && qtKey <= Qt::Key_F24) return 124 + (qtKey - Qt::Key_F13);
    for (const auto& pair : kSpecialKeys) {
        if (pair.qt == qtKey) return pair.vk;
    }
    return 0;
}

int vkToQtKey(int vk) {
    if (vk >= 'A' && vk <= 'Z') return vk;
    if (vk >= '0' && vk <= '9') return vk;
    if (vk == 32) return Qt::Key_Space;
    if (vk >= 112 && vk <= 123) return Qt::Key_F1 + (vk - 112);
    for (const auto& pair : kSpecialKeys) {
        if (pair.vk == vk) return pair.qt;
    }
    return 0;
}

ShortcutMap::ShortcutMap() {
    const ShortcutContext G = ShortcutContext::Global;
    const ShortcutContext C = ShortcutContext::Canvas;
    const ShortcutContext T = ShortcutContext::Timeline;
    m_actions = {
        make(QStringLiteral("UNDO"), QStringLiteral("Отменить"), G, {chord(90, true)}, true),
        make(QStringLiteral("REDO"), QStringLiteral("Повторить"), G, {chord(90, true, true), chord(89, true)}, true),
        make(QStringLiteral("SAVE"), QStringLiteral("Сохранить проект"), G, {chord(83, true)}, true),
        make(QStringLiteral("SAVE_AS"), QStringLiteral("Сохранить как…"), G, {chord(83, true, true)}, true),
        make(QStringLiteral("NEW_PROJECT"), QStringLiteral("Новый проект"), G, {chord(78, true)}, true),
        make(QStringLiteral("OPEN_PSD"), QStringLiteral("Открыть PSD"), G, {chord(79, true)}, true),
        make(QStringLiteral("SETTINGS"), QStringLiteral("Настройки"), G, {chord(44, true)}, true),
        make(QStringLiteral("RESET_VIEW"), QStringLiteral("Сбросить вид"), G, {chord(48, true)}),
        make(QStringLiteral("HELP"), QStringLiteral("Справка по клавишам"), G, {chord(112)}),
        make(QStringLiteral("TOOL_BRUSH"), QStringLiteral("Кисть"), C, {chord(66)}),
        make(QStringLiteral("TOOL_MARKER"), QStringLiteral("Маркер"), C, {chord(77, true)}),
        make(QStringLiteral("TOOL_BUCKET"), QStringLiteral("Заливка области"), C, {chord(71)}),
        make(QStringLiteral("TOOL_MARQUEE"), QStringLiteral("Прямоугольное выделение"), C, {chord(77)}),
        make(QStringLiteral("TOOL_LASSO"), QStringLiteral("Свободное выделение"), C, {chord(76)}),
        make(QStringLiteral("SELECT_ALL"), QStringLiteral("Выделить всё"), C, {chord(65, true)}),
        make(QStringLiteral("DESELECT"), QStringLiteral("Снять выделение"), C, {chord(68, true)}),
        make(QStringLiteral("CLEAR_SELECTION_PIXELS"), QStringLiteral("Очистить выделение"), C, {chord(46)}),
        make(QStringLiteral("FILL_SELECTION"), QStringLiteral("Залить выделение"), C, {chord(8, false, false, true)}),
        // Bare E is momentary; Ctrl+E selects the persistent eraser tool.
        make(QStringLiteral("TOOL_ERASER"), QStringLiteral("Ластик"), C, {chord(69, true)}),
        make(QStringLiteral("TOOL_EYEDROPPER"), QStringLiteral("Пипетка"), C, {chord(73)}),
        make(QStringLiteral("TOOL_HAND"), QStringLiteral("Рука"), C, {chord(72)}),
        make(QStringLiteral("TOOL_ZOOM"), QStringLiteral("Лупа"), C, {chord(90)}),
        make(QStringLiteral("CANCEL_TOOL"), QStringLiteral("Выйти из инструмента"), C, {chord(27)}),
        make(QStringLiteral("BRUSH_SMALLER"), QStringLiteral("Кисть меньше"), C, {chord(219), chord(219, false, true)}),
        make(QStringLiteral("BRUSH_LARGER"), QStringLiteral("Кисть больше"), C, {chord(221), chord(221, false, true)}),
        make(QStringLiteral("ZOOM_IN"), QStringLiteral("Приблизить"), C,
             {chord(61), chord(521), chord(107), chord(61, false, true)}),
        make(QStringLiteral("ZOOM_OUT"), QStringLiteral("Отдалить"), C, {chord(45), chord(109)}),
        make(QStringLiteral("PLAY_TOGGLE"), QStringLiteral("Воспроизведение"), T, {chord(32)}),
        make(QStringLiteral("FRAME_PREV"), QStringLiteral("Кадр назад"), T, {chord(37)}),
        make(QStringLiteral("FRAME_NEXT"), QStringLiteral("Кадр вперёд"), T, {chord(39)}),
    };
}

const ShortcutAction* ShortcutMap::action(const QString& id) const {
    for (const auto& entry : m_actions) {
        if (entry.id == id) return &entry;
    }
    return nullptr;
}

QVector<KeyChord> ShortcutMap::chords(const QString& id) const {
    const auto overridden = m_overrides.constFind(id);
    if (overridden != m_overrides.constEnd()) return overridden.value();
    const ShortcutAction* entry = action(id);
    return entry ? entry->defaults : QVector<KeyChord>{};
}

bool ShortcutMap::isCustomized(const QString& id) const { return m_overrides.contains(id); }

bool ShortcutMap::hasBindingForKey(int vk) const {
    for (const auto& entry : m_actions) {
        for (const auto& chord : chords(entry.id)) {
            if (chord.key == vk) return true;
        }
    }
    return false;
}

bool ShortcutMap::assign(const QString& id, const QVector<KeyChord>& bindings) {
    if (!action(id)) return false;
    QVector<KeyChord> unique;
    for (const auto& c : bindings) {
        if (!unique.contains(c)) unique << c;
    }
    m_overrides[id] = unique;
    bool stole = false;
    for (const auto& other : m_actions) {
        if (other.id == id) continue;
        const QVector<KeyChord> current = chords(other.id);
        QVector<KeyChord> kept;
        QVector<KeyChord> taken;
        for (const auto& c : current) {
            if (unique.contains(c)) taken << c;
            else kept << c;
        }
        if (taken.isEmpty()) continue;
        m_overrides[other.id] = kept;
        m_removedBy[other.id] += taken;
        stole = true;
    }
    return stole;
}

void ShortcutMap::reset(const QString& id) {
    m_overrides.remove(id);
    restoreTakenChords();
}

void ShortcutMap::resetAll() {
    m_overrides.clear();
    m_removedBy.clear();
}

void ShortcutMap::restoreTakenChords() {
    if (m_removedBy.isEmpty()) return;
    const auto pending = m_removedBy;
    m_removedBy.clear();
    for (auto it = pending.constBegin(); it != pending.constEnd(); ++it) {
        const QString& owner = it.key();
        const ShortcutAction* entry = action(owner);
        if (!entry) continue;
        QVector<KeyChord> merged = chords(owner);
        for (const auto& c : it.value()) {
            bool busy = false;
            for (const auto& other : m_actions) {
                if (other.id == owner) continue;
                if (chords(other.id).contains(c)) {
                    busy = true;
                    break;
                }
            }
            if (!busy && !merged.contains(c)) merged << c;
        }
        if (merged == entry->defaults) m_overrides.remove(owner);
        else m_overrides[owner] = merged;
    }
}

QString ShortcutMap::actionFor(const KeyChord& chord, bool inTextField, bool popupOpen,
                               bool timelineActive) const {
    // Ровно тот же порядок, что в Compose-версии (`ShortcutRegistry.resolve`):
    //   1) сначала ищем владельца комбинации — конкретный контекст перекрывает глобальный;
    //   2) затем отсекаем по состоянию интерфейса (ввод текста, попап) — и нажатие
    //      считается неразобранным, а не «переезжает» на другое действие.
    QVector<ShortcutContext> active{ShortcutContext::Canvas};
    if (timelineActive) active << ShortcutContext::Timeline;
    active << ShortcutContext::Global;

    const ShortcutAction* found = nullptr;
    for (ShortcutContext context : active) {
        for (const auto& entry : m_actions) {
            if (entry.context != context) continue;
            if (chords(entry.id).contains(chord)) {
                found = &entry;
                break;
            }
        }
        if (found) break;
    }
    if (!found) return {};
    if (inTextField && !found->worksInText) return {};
    if (popupOpen && found->context != ShortcutContext::Global) return {};
    return found->id;
}

QVector<std::tuple<KeyChord, QString, QString>> ShortcutMap::shadowed() const {
    QVector<std::tuple<KeyChord, QString, QString>> result;
    QVector<QPair<KeyChord, QString>> seen;
    for (const auto& entry : m_actions) {
        for (const auto& c : chords(entry.id)) {
            bool duplicate = false;
            for (const auto& known : seen) {
                if (known.first == c) {
                    result.append(std::make_tuple(c, known.second, entry.id));
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) seen.append({c, entry.id});
        }
    }
    return result;
}

QString ShortcutMap::summary() const {
    int disabled = 0;
    for (const auto& entry : m_actions) {
        if (chords(entry.id).isEmpty()) ++disabled;
    }
    QString text = QStringLiteral("профиль: действий %1, перенастроено %2")
                       .arg(m_actions.size())
                       .arg(m_overrides.size());
    if (disabled > 0) text += QStringLiteral(", без клавиши %1").arg(disabled);
    const auto conflicts = shadowed();
    if (!conflicts.isEmpty()) {
        text += QStringLiteral(", конфликтов %1: ").arg(conflicts.size());
        QStringList bits;
        for (const auto& item : conflicts) {
            bits << QStringLiteral("%1 → %2/%3")
                        .arg(std::get<0>(item).display(), std::get<1>(item), std::get<2>(item));
        }
        text += bits.join(QStringLiteral("; "));
    }
    return text;
}

QString ShortcutMap::toJson() const {
    QStringList lines;
    lines << QStringLiteral("{");
    lines << QStringLiteral("  \"version\": 1,");
    lines << QStringLiteral("  \"profile\": \"vibetoon\",");
    lines << QStringLiteral("  \"bindings\": {");
    // Порядок — как в списке действий, а не как в QHash: профиль должен стабильно
    // сравниваться в git-diff, если пользователь держит его в репозитории.
    QStringList entries;
    for (const auto& entry : m_actions) {
        const auto overridden = m_overrides.constFind(entry.id);
        if (overridden == m_overrides.constEnd()) continue;
        QStringList tokens;
        for (const auto& c : overridden.value()) tokens << QStringLiteral("\"%1\"").arg(c.token());
        entries << QStringLiteral("    \"%1\": [%2]").arg(entry.id, tokens.join(QStringLiteral(", ")));
    }
    lines << entries.join(QStringLiteral(",\n"));
    lines << QStringLiteral("  }");
    lines << QStringLiteral("}");
    return lines.join(QLatin1Char('\n')) + QLatin1Char('\n');
}

int ShortcutMap::loadJson(const QString& text) {
    const QRegularExpression actionPattern(QStringLiteral("\"([A-Za-z_]+)\"\\s*:\\s*\\[([^\\]]*)\\]"));
    const QRegularExpression tokenPattern(QStringLiteral("\"([^\"]*)\""));
    QVector<QPair<QString, QVector<KeyChord>>> parsed;
    auto matches = actionPattern.globalMatch(text);
    while (matches.hasNext()) {
        const auto match = matches.next();
        const QString id = match.captured(1);
        if (!action(id)) continue;
        QVector<KeyChord> list;
        auto tokens = tokenPattern.globalMatch(match.captured(2));
        while (tokens.hasNext()) {
            const auto token = KeyChord::parse(tokens.next().captured(1));
            if (token.has_value()) list << *token;
        }
        parsed.append({id, list});
    }
    // Пустой или недописанный профиль не должен обнулять привязки.
    if (parsed.isEmpty()) return 0;
    m_overrides.clear();
    m_removedBy.clear();
    for (const auto& item : parsed) assign(item.first, item.second);
    return parsed.size();
}

bool ShortcutMap::save(const QString& path) const {
    QSaveFile file(path);
    QDir().mkpath(QFileInfo(path).absolutePath());
    if (!file.open(QIODevice::WriteOnly | QIODevice::Text)) return false;
    const QByteArray data = toJson().toUtf8();
    if (file.write(data) != data.size()) {
        file.cancelWriting();
        return false;
    }
    return file.commit();  // атомарная замена: обрезанного профиля не остаётся
}

int ShortcutMap::load(const QString& path) {
    QFile file(path);
    if (!file.exists()) return 0;
    if (!file.open(QIODevice::ReadOnly | QIODevice::Text)) return 0;
    return loadJson(QString::fromUtf8(file.readAll()));
}

QString ShortcutMap::defaultProfilePath() {
    const QString home = QStandardPaths::writableLocation(QStandardPaths::HomeLocation);
    return QDir(home).filePath(QStringLiteral(".vibetoon/shortcuts.json"));
}

}  // namespace vt
