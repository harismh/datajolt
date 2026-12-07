"""Create an instrumented copy of query.cpp from the frozen source, outside the checkout."""
import argparse
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("source", type=Path)
parser.add_argument("out", type=Path)
args = parser.parse_args()
code = args.source.read_text()

def replace(old, new):
    global code
    if code.count(old) != 1:
        raise ValueError(f"Unexpected source around {old}")
    code = code.replace(old, new)

replace("    auto keep = [&](uint64_t id) {",
        '    uint64_t visits = 0;\n    const char *route = first ? "span" : "retain";\n'
        '    auto keep = [&](uint64_t id) {\n      ++visits;')
replace("        entity->visit(g.lo, g.hi, visit);",
        '        route = "entity-domain";\n        entity->visit(g.lo, g.hi, visit);')
replace("        db.references.visit(*ref, g.lo, g.hi, domain->keys, visit);",
        '        route = "reference-posting";\n        db.references.visit(*ref, g.lo, g.hi, domain->keys, visit);')
replace("    if (!first && old == g.candidates.size())",
        '    std::fprintf(stderr, "DSB-FILTER %s %s %llu %zu %zu %zu\\n", g.entity.c_str(), route,\n'
        '                 static_cast<unsigned long long>(visits), old, g.candidates.size(), constraints.size());\n'
        '    if (!first && old == g.candidates.size())')
args.out.write_text(code)
