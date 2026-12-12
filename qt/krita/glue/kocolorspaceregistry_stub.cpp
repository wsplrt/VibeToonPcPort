// НАШ файл (не из Krita).
//
// Заглушка реестра цветовых пространств для Блока 6.
//
// Зачем она нужна: шаблоны pigment `KoColorSpaceAbstract::createDarkenAdjustment()` и
// `KoSimpleColorSpace::fromRgbA16()` (оба виртуальные, а значит попадают в vtable любого
// конкретного пространства, включая наше RGBA8) обращаются к
// `KoColorSpaceRegistry::instance()->lab16()/rgb16()`. Реестр — это вся инфраструктура
// цветокоррекции Krita: фабрики пространств, icc-движок lcms2, кеш конверсий (~70 файлов
// замыкания). В Блок 6 он не входит (Блок 7), поэтому символы реестра определяются здесь,
// но не работают: любой вызов — громкое падение с понятным сообщением, а не тихая ошибка.
//
// Пути, которые сюда попадают, в Блоке 6 не используются:
//   * createDarkenAdjustment() — затемнение/осветление кистью «затемнить» (paintop'ы, Блок 7);
//   * fromRgbA16()/toRgbA16() — конверсия 16-битного RGBA (icc/конверсии, Блок 7).
// Наш тайловый слой (vt::TileSurface) работает только с RGBA8 и операцией OVER.
#include "KoColorSpace.h"
#include "KoColorSpaceRegistry.h"
#include "KoAlphaMaskApplicatorBase.h"
#include "KoAlphaMaskApplicatorFactory.h"

#include <QDebug>

namespace {

[[noreturn]] void registryNotAvailable(const char *what) {
    qCritical("KoColorSpaceRegistry::%s: реестр цветовых пространств Krita в порте ещё не "
              "перенесён (Блок 6 работает без него; см. docs/qt/krita-blocks.md §6). "
              "Появится в Блоке 7.",
              what);
    qFatal("KoColorSpaceRegistry недоступен в Блоке 6");
}

}  // namespace

KoColorSpaceRegistry *KoColorSpaceRegistry::instance() {
    registryNotAvailable("instance");
}

const KoColorSpace *KoColorSpaceRegistry::rgb16(const QString &profileName) {
    Q_UNUSED(profileName)
    registryNotAvailable("rgb16");
}

const KoColorSpace *KoColorSpaceRegistry::lab16(const QString &profileName) {
    Q_UNUSED(profileName)
    registryNotAvailable("lab16");
}

// Вторая заглушка того же рода: фабрика alpha-mask-применителей. Конструктор шаблона
// KoColorSpaceAbstract (а значит и наш RGBA8) просит её у KoID глубины, а реализация фабрики
// в Krita — многопроцессорная (SSE2/AVX2, генерируемый CMake-заголовок
// KoMultiArchBuildSupport.h). В Блоке 6 маска альфы не рисуется, поэтому фабрика возвращает
// nullptr; когда придёт alphaMask()/paintop'ы (Блок 7), здесь появится простая реализация
// на цикле, как KoAlphaMaskApplicatorBase.
KoAlphaMaskApplicatorBase *KoAlphaMaskApplicatorFactory::create(KoID depthId, int numChannels,
                                                              int alphaPos) {
    Q_UNUSED(depthId)
    Q_UNUSED(numChannels)
    Q_UNUSED(alphaPos)
    return nullptr;
}
