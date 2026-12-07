// Check the sampling guard used to defer broad text leaves.
#include "query.cpp"
#include <cassert>

int main() {
  constexpr uint64_t base = 73, width = 32768, text_width = 32768;
  std::vector<uint32_t> refs(width, 7);
  std::vector<char> present(width / 8, static_cast<char>(0xff));
  const BlobSource source([&](std::string_view name) {
    if (name == "0.v")
      return std::string_view(reinterpret_cast<const char *>(refs.data()),
                              refs.size() * sizeof(uint32_t));
    return std::string_view(present.data(), present.size());
  });
  const Column ref(source, 0, "ref", 'r', 4, base, base + width - 1, width);
  Group producer;
  producer.lo = base;
  producer.hi = base + width - 1;
  Field field(&ref);
  producer.joins.emplace("key", field);
  Plan::Domains domains;
  domains["key"].add(11);
  size_t budget = 2;

  assert(Plan::small_reference_output(producer, domains, text_width, budget));
  assert(budget == 1);
  std::fill(refs.begin(), refs.end(), 11);
  assert(!Plan::small_reference_output(producer, domains, text_width, budget));
  assert(budget == 0);
  std::fill(refs.begin(), refs.end(), 7);
  assert(!Plan::small_reference_output(producer, domains, text_width, budget));

  budget = 1;
  std::fill(refs.begin(), refs.end(), 11);
  std::fill(present.begin(), present.end(), 0);
  assert(Plan::small_reference_output(producer, domains, text_width, budget));
  assert(budget == 0);

  field.optional = true;
  assert(!Plan::direct_reference(producer, field));
  field.optional = false;
  field.shift = 1;
  assert(!Plan::direct_reference(producer, field));
  field.shift = 0;
  field.computed = std::make_shared<Test>(Test{[](uint64_t id) { return num(id); }});
  assert(!Plan::direct_reference(producer, field));
  field.computed.reset();
  producer.lo = 1;
  assert(!Plan::direct_reference(producer, field));
}
