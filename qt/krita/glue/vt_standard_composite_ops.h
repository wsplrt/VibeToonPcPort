// SPDX-FileCopyrightText: 2026 VibeToon contributors
// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// НАШ файл (не из Krita).
//
// Минимальный набор композитных операций pigment для цветовых пространств порта.
//
// Зачем: в upstream каждое пространство вызывает `addStandardCompositeOps<...>()` из
// `compositeops/KoCompositeOps.h`, а тот подключает 20+ операций и `KoOptimizedCompositeOpFactory`,
// которой нужны SIMD-заголовки xsimd и генерируемый CMake-файл `KoMultiArchBuildSupport.h`
// (многопроцессорная сборка Krita). В порте этих зависимостей нет, поэтому:
//   * берём те операции pigment, которые работают на чистых шаблонах (`KoCompositeOpOver`,
//     `KoCompositeOpErase`) — код Krita без изменений;
//   * остальные (MULTIPLY, SCREEN, ALPHA_DARKEN, BURN, DODGE, OVERLAY, …) появятся вместе с
//     paintop'ами и SIMD-фабрикой в Блоке 8.
// Наш тайловый слой (`vt::TileSurface`) пользуется OVER, отмена штриха — ERASE.
#pragma once

#include "KoColorSpace.h"
#include "KoCompositeOpAlphaDarken.h"
#include "KoCompositeOpErase.h"
#include "KoCompositeOpOver.h"

// Параметры Alpha Darken — из compositeops/KoAlphaDarkenParamsWrapper.h (Krita).
#include "compositeops/KoAlphaDarkenParamsWrapper.h"

bool useCreamyAlphaDarken();

template <class _Traits_>
inline void vtAddBasicCompositeOps(KoColorSpace *cs)
{
    cs->addCompositeOp(new KoCompositeOpOver<_Traits_>(cs));
    cs->addCompositeOp(new KoCompositeOpErase<_Traits_>(cs));
}

/**
 * Замена `createAlphaDarkenCompositeOp<...>()` из `compositeops/KoCompositeOps.h`: тот выбирает
 * SIMD-реализацию через `KoOptimizedCompositeOpFactory`, нам нужна шаблонная (та же логика
 * Alpha Darken, без xsimd). Используется пространством `KoAlphaColorSpace`.
 */
template <class _Traits_>
inline KoCompositeOp *vtCreateAlphaDarkenCompositeOp(const KoColorSpace *cs)
{
    return useCreamyAlphaDarken()
               ? static_cast<KoCompositeOp *>(new KoCompositeOpAlphaDarken<_Traits_, KoAlphaDarkenParamsWrapperCreamy>(cs))
               : static_cast<KoCompositeOp *>(new KoCompositeOpAlphaDarken<_Traits_, KoAlphaDarkenParamsWrapperHard>(cs));
}

template <class _Traits_>
inline KoCompositeOp *vtCreateAlphaDarkenClampCompositeOp(const KoColorSpace *cs)
{
    return new KoCompositeOpAlphaDarken<_Traits_, KoAlphaDarkenParamsWrapperCreamy, false>(cs);
}
