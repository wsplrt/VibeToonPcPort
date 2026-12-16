// SPDX-FileCopyrightText: 2026 VibeToon contributors
// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// НАШ файл (не из Krita).
//
// Заглушка фабрики alpha-mask-применителей pigment.
//
// В Krita `KoAlphaMaskApplicatorFactory::create()` — многопроцессорная (SSE2/AVX2) фабрика:
// её реализация требует сгенерированного CMake-заголовка `KoMultiArchBuildSupport.h` и
// xsimd. Конструктор шаблона `KoColorSpaceAbstract` (а с ним каждое пространство, включая
// наши RGBA8/RGBA16/Lab) просит у фабрики применитель по глубине канала — значит, символ
// должен существовать. В Блоке 7 маски альфы не рисуются (это paintop'ы и выделения,
// Блок 8), поэтому фабрика возвращает nullptr: `alphaMaskApplicator()` будет пустым.
//
// История: в Блоке 6 этот файл также содержал заглушку `KoColorSpaceRegistry` и
// `KoFallBackColorTransformation` — обе больше не нужны: реестр цветовых пространств и
// обёртка трансформаций теперь настоящие (libs/pigment/KoColorSpaceRegistry.cpp,
// libs/pigment/KoFallBackColorTransformation.cpp).
#include "KoAlphaMaskApplicatorBase.h"
#include "KoAlphaMaskApplicatorFactory.h"

KoAlphaMaskApplicatorBase *KoAlphaMaskApplicatorFactory::create(KoID depthId, int numChannels,
                                                              int alphaPos) {
    Q_UNUSED(depthId)
    Q_UNUSED(numChannels)
    Q_UNUSED(alphaPos)
    return nullptr;
}
