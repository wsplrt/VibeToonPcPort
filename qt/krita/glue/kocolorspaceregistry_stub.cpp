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
#include "KoColorTransformation.h"
#include "KoFallBackColorTransformation.h"

#include <QVariant>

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

// Третья заглушка: `KoFallBackColorTransformation` (обёртка «преобразование цвета + конверсия
// пространства»). Её создаёт только `KoColorSpaceAbstract::createDarkenAdjustment()` —
// затемнение кистью, то есть paintop'ы Блока 7; сама обёртка требует кеша конверсий
// (`KoColorConversionCache`), реестра и icc-движка. В Блоке 6 объект не создаётся, поэтому
// все члены определены здесь: конструкторы громко падают (qFatal), а методы-заглушки
// ничего не делают. Так линковка честная, а случайное использование не проходит молча.
struct KoFallBackColorTransformation::Private {
};

KoFallBackColorTransformation::KoFallBackColorTransformation(const KoColorSpace *cs,
                                                             const KoColorSpace *fallBackCS,
                                                             KoColorTransformation *transfo)
    : KoColorTransformation()
    , d(nullptr) {
    Q_UNUSED(cs)
    Q_UNUSED(fallBackCS)
    delete transfo;
    qFatal("KoFallBackColorTransformation: конверсии цвета и icc-движок появятся в Блоке 7");
}

KoFallBackColorTransformation::KoFallBackColorTransformation(
    KoColorConversionTransformation *csToFallBack,
    KoColorConversionTransformation *fallBackToCs,
    KoColorTransformation *transfo)
    : KoColorTransformation()
    , d(nullptr) {
    Q_UNUSED(csToFallBack)
    Q_UNUSED(fallBackToCs)
    delete transfo;
    qFatal("KoFallBackColorTransformation: конверсии цвета и icc-движок появятся в Блоке 7");
}

KoFallBackColorTransformation::~KoFallBackColorTransformation() = default;

void KoFallBackColorTransformation::transform(const quint8 *src, quint8 *dst, qint32 nPixels) const {
    Q_UNUSED(src)
    Q_UNUSED(dst)
    Q_UNUSED(nPixels)
}

QList<QString> KoFallBackColorTransformation::parameters() const {
    return {};
}

int KoFallBackColorTransformation::parameterId(const QString &name) const {
    Q_UNUSED(name)
    return -1;
}

void KoFallBackColorTransformation::setParameter(int id, const QVariant &parameter) {
    Q_UNUSED(id)
    Q_UNUSED(parameter)
}
