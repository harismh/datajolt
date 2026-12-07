#include "query.cpp"
#include <cassert>

namespace {
Expr variable(std::string name) {
  Expr value;
  value.type = 'v';
  value.text = std::move(name);
  return value;
}
Expr string_value(std::string text) {
  Expr value;
  value.type = 's';
  value.text = std::move(text);
  return value;
}
Expr scalar_value(char type) {
  Expr value;
  value.type = type;
  return value;
}
Expr integer_value(int64_t number) {
  Expr value;
  value.type = 'i';
  value.number = number;
  return value;
}
Expr membership(std::string op, std::vector<Expr> alternatives) {
  Expr values;
  values.type = 'l';
  values.args = std::move(alternatives);
  Expr call;
  call.type = 'c';
  call.text = std::move(op);
  call.args.push_back(variable("value"));
  call.args.push_back(std::move(values));
  return call;
}
Val evaluate(const Expr &expr, Val input) {
  Store db;
  ResolveField resolve = [input](const std::string &) {
    return Test{[input](uint64_t) { return input; }};
  };
  return compile(db, resolve, expr).f(1);
}
void expect_string(const Expr &expr, Val input, std::string_view expected) {
  const auto actual = evaluate(expr, input);
  assert(actual.k == String && actual.s == expected);
}
} // namespace

int main() {
  const auto many = std::vector<Expr>{string_value("Able"), string_value("Zulu"),
                                      string_value("\xee\xa0\x80"),
                                      string_value("\xf0\x90\x80\x80")};
  auto exact = membership("in", many);
  expect_string(exact, {String, 0, "Zulu"}, "Zulu");
  assert(evaluate(exact, {String, 0, "missing"}).k == Nil);

  auto unicode = membership("in", many);
  expect_string(unicode, {String, 0, "\xf0\x90\x80\x80"}, "\xf0\x90\x80\x80");
  assert(order({String, 0, "\xf0\x90\x80\x80"},
               {String, 0, "\xee\xa0\x80"}) < 0);

  auto mixed = membership("in", {scalar_value('n'), scalar_value('b'),
                                  string_value("Zulu"), integer_value(42)});
  expect_string(mixed, {String, 0, "Zulu"}, "Zulu");
  assert(evaluate(mixed, boolean(false)).k == Bool &&
         !truth(evaluate(mixed, boolean(false))));
  assert(evaluate(mixed, {}).k == Nil);

  auto mixed_not_in = membership("not-in", {scalar_value('n'), scalar_value('b'),
                                            string_value("Zulu"), integer_value(42)});
  const auto false_not_in = evaluate(mixed_not_in, boolean(false));
  assert(false_not_in.k == Bool && truth(false_not_in));

  auto all_string_not_in = membership("not-in", many);
  const auto found = evaluate(all_string_not_in, {String, 0, "Zulu"});
  const auto absent = evaluate(all_string_not_in, {String, 0, "missing"});
  assert(found.k == Bool && !truth(found));
  assert(absent.k == Bool && truth(absent));
}
