#pragma once
#include <atomic>
#include <cstddef>
#include <vector>

namespace onion {

// Single-producer / single-consumer lock-free float ring. Safe to use from an audio callback.
class SpscRing {
public:
    explicit SpscRing(size_t minCapacity) {
        size_t c = 1;
        while (c < minCapacity) c <<= 1;
        buf_.assign(c, 0.f);
        mask_ = c - 1;
    }
    size_t write(const float* d, size_t n) {
        size_t h = head_.load(std::memory_order_relaxed);
        size_t t = tail_.load(std::memory_order_acquire);
        size_t space = buf_.size() - (h - t);
        if (n > space) n = space;
        for (size_t i = 0; i < n; i++) buf_[(h + i) & mask_] = d[i];
        head_.store(h + n, std::memory_order_release);
        return n;
    }
    size_t read(float* d, size_t n) {
        size_t h = head_.load(std::memory_order_acquire);
        size_t t = tail_.load(std::memory_order_relaxed);
        size_t avail = h - t;
        if (n > avail) n = avail;
        for (size_t i = 0; i < n; i++) d[i] = buf_[(t + i) & mask_];
        tail_.store(t + n, std::memory_order_release);
        return n;
    }
    // Consumer side only.
    void discard(size_t n) {
        size_t h = head_.load(std::memory_order_acquire);
        size_t t = tail_.load(std::memory_order_relaxed);
        size_t avail = h - t;
        if (n > avail) n = avail;
        tail_.store(t + n, std::memory_order_release);
    }
    size_t available() const {
        return head_.load(std::memory_order_acquire) - tail_.load(std::memory_order_acquire);
    }
private:
    std::vector<float> buf_;
    size_t mask_ = 0;
    std::atomic<size_t> head_{0}, tail_{0};
};

}  // namespace onion
