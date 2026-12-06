#pragma once
#include <algorithm>
#include <array>
#include <cstdint>
#include <memory>
#include <stdexcept>
#include <vector>

namespace bulk {
// Small domains stay in the key list. On growth, allocate only bitmap pages
// containing a key; the optional key list also drives selective reference
// reads.
class Bits {
  static constexpr size_t inline_limit = 4;
  static constexpr unsigned page_shift = 16;
  using Page = std::array<uint64_t, 1u << (page_shift - 6)>;
  std::vector<std::unique_ptr<Page>> pages;
  bool set_bit(uint32_t x) {
    size_t page = x >> page_shift;
    if (page >= pages.size())
      pages.resize(page + 1);
    if (!pages[page])
      pages[page] = std::make_unique<Page>();
    auto &word = (*pages[page])[(x & 65535) >> 6];
    auto mask = uint64_t(1) << (x & 63);
    if (word & mask)
      return false;
    word |= mask;
    return true;
  }

public:
  static constexpr size_t sparse_limit = 4096;
  size_t count = 0;
  std::vector<uint32_t> keys;
  bool has(uint64_t x) const {
    if (x > UINT32_MAX)
      return false;
    if (count <= inline_limit)
      return std::find(keys.begin(), keys.end(), x) != keys.end();
    auto page = x >> page_shift;
    return page < pages.size() && pages[page] &&
           ((*pages[page])[(x & 65535) >> 6] & (uint64_t(1) << (x & 63)));
  }
  void add(uint64_t x) {
    if (x > UINT32_MAX)
      throw std::runtime_error("Bulk join domain exceeds 32-bit entity range");
    if (count <= inline_limit) {
      if (std::find(keys.begin(), keys.end(), x) != keys.end())
        return;
      if (count < inline_limit) {
        keys.push_back(x);
        ++count;
        return;
      }
      for (auto key : keys)
        set_bit(key);
    }
    if (!set_bit(static_cast<uint32_t>(x)))
      return;
    ++count;
    if (count <= sparse_limit)
      keys.push_back(x);
    else if (count == sparse_limit + 1)
      keys.clear();
  }
  template <class F> void visit(uint64_t lo, uint64_t hi, F emit) const {
    if (hi < lo || lo > UINT32_MAX)
      return;
    if (!keys.empty()) {
      for (auto key : keys)
        if (lo <= key && key <= hi)
          emit(key);
      return;
    }
    auto last = std::min<uint64_t>(pages.size(), (hi >> page_shift) + 1);
    for (size_t p = lo >> page_shift; p < last; ++p) {
      if (!pages[p])
        continue;
      for (size_t w = 0; w < pages[p]->size(); ++w) {
        auto bits = (*pages[p])[w];
        while (bits) {
          uint64_t id =
              (uint64_t(p) << page_shift) + w * 64 + __builtin_ctzll(bits);
          if (lo <= id && id <= hi)
            emit(id);
          bits &= bits - 1;
        }
      }
    }
  }
};
} // namespace bulk
