#pragma once
#include <algorithm>
#include <array>
#include <cstdint>
#include <map>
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
  std::map<uint64_t, std::unique_ptr<Page>> wide_pages;
  std::vector<uint64_t> wide_keys;
  bool wide = false;
  Page *page_for(uint64_t x) {
    const auto page = x >> page_shift;
    if (x > UINT32_MAX) {
      auto &data = wide_pages[page];
      if (!data)
        data = std::make_unique<Page>();
      return data.get();
    }
    if (page >= pages.size())
      pages.resize(page + 1);
    if (!pages[page])
      pages[page] = std::make_unique<Page>();
    return pages[page].get();
  }
  const Page *find_page(uint64_t x) const {
    const auto page = x >> page_shift;
    if (x > UINT32_MAX) {
      auto found = wide_pages.find(page);
      return found == wide_pages.end() ? nullptr : found->second.get();
    }
    return page < pages.size() ? pages[page].get() : nullptr;
  }
  bool set_bit(uint64_t x) {
    auto &word = (*page_for(x))[(x & 65535) >> 6];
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
  bool narrow() const { return !wide; }
  bool has(uint64_t x) const {
    if (count <= inline_limit) {
      if (wide)
        return std::find(wide_keys.begin(), wide_keys.end(), x) != wide_keys.end();
      return x <= UINT32_MAX &&
             std::find(keys.begin(), keys.end(), x) != keys.end();
    }
    const auto *page = find_page(x);
    return page && ((*page)[(x & 65535) >> 6] & (uint64_t(1) << (x & 63)));
  }
  // For scan loops that have already selected the bitmap representation.
  uint64_t narrow_bitmap_word(uint32_t value) const {
    const auto page = value >> page_shift;
    if (page >= pages.size() || !pages[page])
      return 0;
    return (*pages[page])[(value & 65535) >> 6];
  }
  bool has_narrow_bitmap(uint32_t value) const {
    return (narrow_bitmap_word(value) & (uint64_t(1) << (value & 63))) != 0;
  }
  void add(uint64_t x) {
    if (x > UINT32_MAX && !wide) {
      wide = true;
      wide_keys.assign(keys.begin(), keys.end());
      keys.clear();
    }
    if (count <= inline_limit) {
      if (has(x))
        return;
      if (count < inline_limit) {
        if (wide)
          wide_keys.push_back(x);
        else
          keys.push_back(static_cast<uint32_t>(x));
        ++count;
        return;
      }
      if (wide) {
        for (auto key : wide_keys)
          set_bit(key);
      } else {
        for (auto key : keys)
          set_bit(key);
      }
    }
    if (!set_bit(x))
      return;
    ++count;
    if (count <= sparse_limit) {
      if (wide)
        wide_keys.push_back(x);
      else
        keys.push_back(static_cast<uint32_t>(x));
    } else if (count == sparse_limit + 1) {
      keys.clear();
      wide_keys.clear();
    }
  }
  template <class F> void visit(uint64_t lo, uint64_t hi, F emit) const {
    if (hi < lo)
      return;
    if (!keys.empty() || !wide_keys.empty()) {
      if (wide) {
        for (auto key : wide_keys)
          if (lo <= key && key <= hi)
            emit(key);
      } else {
        for (auto key : keys)
          if (lo <= key && key <= hi)
            emit(key);
      }
      return;
    }
    auto visit_page = [&](uint64_t number, const Page &page) {
      for (size_t w = 0; w < page.size(); ++w) {
        auto bits = page[w];
        while (bits) {
          const auto id =
              (number << page_shift) + w * 64 + __builtin_ctzll(bits);
          if (lo <= id && id <= hi)
            emit(id);
          bits &= bits - 1;
        }
      }
    };
    const auto first = lo >> page_shift;
    const auto last = hi >> page_shift;
    for (size_t p = first; p < pages.size() && p <= last; ++p)
      if (pages[p])
        visit_page(p, *pages[p]);
    for (auto it = wide_pages.lower_bound(first);
         it != wide_pages.end() && it->first <= last; ++it)
      visit_page(it->first, *it->second);
  }
};
} // namespace bulk
