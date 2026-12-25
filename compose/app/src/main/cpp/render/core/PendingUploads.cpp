#include "render/core/PendingUploads.h"

#include <mutex>
#include <unordered_map>

namespace vt::pending {
namespace {

struct Queue {
    std::mutex mutex;
    std::unordered_map<int, PendingImage> images;
    std::unordered_map<int, uint64_t> tickets;
    uint64_t nextTicket = 1;
};

Queue& queue() {
    static Queue instance;
    return instance;
}

bool validate(const uint8_t* pixels, int width, int height, int stride) {
    if (!pixels || width <= 0 || height <= 0 || stride <= 0 || width > 16384 || height > 16384) return false;
    return static_cast<int64_t>(stride) >= static_cast<int64_t>(width) * 4;
}

}  // namespace

uint64_t upload(int layerId, const uint8_t* pixels, int width, int height, int stride) {
    if (!validate(pixels, width, height, stride)) return 0;
    Queue& q = queue();
    std::lock_guard<std::mutex> guard(q.mutex);
    PendingImage image;
    image.width = width;
    image.height = height;
    image.stride = stride;
    image.pixels.assign(pixels, pixels + static_cast<size_t>(stride) * static_cast<size_t>(height));
    image.ticket = q.nextTicket++;
    q.tickets[layerId] = image.ticket;
    q.images[layerId] = std::move(image);
    return q.tickets[layerId];
}

bool uploadIfCurrent(int layerId, const uint8_t* pixels, int width, int height, int stride, uint64_t expectedTicket) {
    Queue& q = queue();
    {
        std::lock_guard<std::mutex> guard(q.mutex);
        const auto it = q.tickets.find(layerId);
        const uint64_t current = it == q.tickets.end() ? 0 : it->second;
        if (expectedTicket == 0 || current != expectedTicket) return false;
    }
    return upload(layerId, pixels, width, height, stride) != 0;
}

bool hasPending(int layerId) {
    Queue& q = queue();
    std::lock_guard<std::mutex> guard(q.mutex);
    return q.images.find(layerId) != q.images.end();
}

uint64_t ticket(int layerId) {
    Queue& q = queue();
    std::lock_guard<std::mutex> guard(q.mutex);
    const auto it = q.tickets.find(layerId);
    return it == q.tickets.end() ? 0 : it->second;
}

bool take(int layerId, PendingImage& out) {
    Queue& q = queue();
    std::lock_guard<std::mutex> guard(q.mutex);
    const auto it = q.images.find(layerId);
    if (it == q.images.end()) return false;
    out = std::move(it->second);
    q.images.erase(it);
    return true;
}

uint64_t totalBytes() {
    Queue& q = queue();
    std::lock_guard<std::mutex> guard(q.mutex);
    uint64_t total = 0;
    for (const auto& entry : q.images) total += entry.second.pixels.size();
    return total;
}

void clear() {
    Queue& q = queue();
    std::lock_guard<std::mutex> guard(q.mutex);
    q.images.clear();
    q.tickets.clear();
}

}  // namespace vt::pending
