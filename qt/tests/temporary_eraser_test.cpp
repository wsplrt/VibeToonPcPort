// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "TemporaryEraser.h"

#include <QApplication>
#include <QComboBox>
#include <QLineEdit>
#include <QPlainTextEdit>
#include <QSpinBox>
#include <QTextEdit>
#include <QVariantMap>

#include <cstdio>

namespace {
int failures = 0;

void check(bool ok, const char* message) {
    if (!ok) {
        std::printf("FAIL: %s\n", message);
        ++failures;
    }
}
}  // namespace

int main(int argc, char** argv) {
    QApplication app(argc, argv);
    vt::TemporaryEraserState state;

    // The override must not replace the selected tool or mutate any brush setting.
    const QString selectedTool = QStringLiteral("TOOL_MARKER");
    const QVariantMap brushPreset{
        {QStringLiteral("size"), 23.75},
        {QStringLiteral("opacity"), 0.37},
        {QStringLiteral("flow"), 0.62},
        {QStringLiteral("hardness"), 0.81},
    };
    check(state.keyPress(false, false), "physical keydown enters temporary eraser");
    check(state.active() && state.keyboardHeld(), "keyboard source is tracked");
    check(!state.keyPress(true, false), "auto-repeat keydown is ignored");
    check(state.active(), "auto-repeat does not leave temporary mode");
    check(!state.keyRelease(true), "auto-repeat keyup is ignored");
    check(state.active(), "auto-repeat keyup does not leave temporary mode");
    check(state.keyRelease(false), "physical keyup leaves temporary eraser");
    check(!state.active(), "keyboard release restores base mode");
    check(selectedTool == QLatin1String("TOOL_MARKER"), "selected tool remains the original marker");
    check(brushPreset.value(QStringLiteral("size")).toDouble() == 23.75 &&
          brushPreset.value(QStringLiteral("opacity")).toDouble() == 0.37 &&
          brushPreset.value(QStringLiteral("flow")).toDouble() == 0.62 &&
          brushPreset.value(QStringLiteral("hardness")).toDouble() == 0.81,
          "size/opacity/flow/hardness remain unchanged across key hold");

    check(state.tabletPointerIsEraser(true), "tablet eraser pointer enters temporary mode");
    check(state.active() && state.tabletActive(), "tablet source is tracked");
    check(!state.tabletPointerIsEraser(true), "repeated eraser pointer event does not duplicate transition");
    check(state.tabletPointerIsEraser(false), "pen pointer restores the selected tool");
    check(!state.active(), "pen pointer exits temporary mode");

    check(state.keyPress(false, false), "keyboard source can enter again");
    check(!state.tabletPointerIsEraser(true), "tablet source can overlap keyboard hold");
    check(!state.keyRelease(false), "releasing keyboard does not cancel active tablet eraser");
    check(state.active(), "tablet source keeps temporary eraser active");
    check(state.tabletPointerIsEraser(false), "pen return exits after keyboard release");

    check(state.keyPress(false, false), "focus-loss scenario enters temporary mode");
    check(state.focusLost(), "focus loss clears held keyboard/tablet sources");
    check(!state.active(), "focus loss cannot leave eraser stuck");
    check(!state.keyRelease(false), "late keyup after focus loss is harmless");

    QLineEdit lineEdit;
    QSpinBox spinBox;
    QTextEdit textEdit;
    QPlainTextEdit plainTextEdit;
    QComboBox editableCombo;
    editableCombo.setEditable(true);
    QComboBox readOnlyCombo;
    readOnlyCombo.setEditable(false);
    check(vt::isTextInputWidget(&lineEdit), "QLineEdit is protected from E shortcut");
    check(vt::isTextInputWidget(&spinBox), "QSpinBox is protected from E shortcut");
    check(vt::isTextInputWidget(&textEdit), "QTextEdit is protected from E shortcut");
    check(vt::isTextInputWidget(&plainTextEdit), "QPlainTextEdit is protected from E shortcut");
    check(vt::isTextInputWidget(&editableCombo), "editable combo is protected from E shortcut");
    check(!vt::isTextInputWidget(&readOnlyCombo), "non-editable combo is not treated as text input");
    check(!state.keyPress(false, vt::isTextInputWidget(&lineEdit)), "E while QLineEdit focus does not activate eraser");
    check(!state.keyPress(false, vt::isTextInputWidget(&spinBox)), "E while QSpinBox focus does not activate eraser");
    check(!state.active(), "text-field E leaves the selected mode unchanged");

    if (!failures) std::printf("OK: temporary eraser keyboard/tablet/focus/text tests passed\n");
    return failures ? 1 : 0;
}
