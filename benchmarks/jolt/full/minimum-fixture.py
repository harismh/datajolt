"""Prepare typed facts for the minimum-join REPL checks."""
from pathlib import Path
from struct import pack
import sys

root = Path(sys.argv[1])
size = int(sys.argv[2])
if not 7 <= size <= 100_000:
    raise ValueError("Expected 7 to 100,000 sensors")
root.mkdir(parents=True, exist_ok=False)
attributes = {
    ":sensor/label": "s", ":sensor/class": "s", ":sensor/unicode-label": "s",
    ":sensor/missing": "s",
    ":receiver/score": "l", ":wire/sensor": "r", ":wire/receiver": "r",
    ":return/sensor": "r", ":return/receiver": "r",
    ":late/rank": "l", ":late/owner": "r", ":late/status": "l",
    ":wide/rank": "l", ":wide/owner": "r",
}
types = {"s": "string", "l": "long", "r": "ref"}
index = {key: i for i, key in enumerate(attributes)}
(root / "schema.tsv").write_text("".join(f"{key} {kind}\n" for key, kind in attributes.items()))
schema = "{" + " ".join(f"{key} {{:db/valueType :db.type/{types[kind]}}}"
                        for key, kind in attributes.items()) + "}"

labels = {1: "!", 2: "A", 3: "B", 4: "😀", 5: "\ue000", 6: "A", 7: "A\x00"}
scores = {1: -1000, 2: 42, 3: -20, 4: 1, 5: 2, 6: 50}
count = 0
with (root / "facts.bin").open("wb") as output:
    def fact(eid, attr, value):
        global count
        output.write(pack(">QB", eid, index[attr]))
        if isinstance(value, str):
            data = value.encode("utf-8")
            output.write(pack(">I", len(data)) + data)
        else:
            output.write(pack(">q", value))
        count += 1

    for sensor in range(1, size + 1):
        receiver = 200_000 + sensor
        fact(sensor, ":sensor/label", labels.get(sensor, f"z{sensor:06}"))
        fact(sensor, ":sensor/class", {4: "unicode", 5: "unicode", 6: "nul", 7: "nul"}.get(sensor, "other"))
        if sensor in (4, 5):
            fact(sensor, ":sensor/unicode-label", labels[sensor])
        fact(receiver, ":receiver/score", scores.get(sensor, sensor))
        fact(400_000 + sensor, ":wire/sensor", sensor)
        fact(400_000 + sensor, ":wire/receiver", receiver)
        # The first label and first score have pairwise support without a cycle.
        fact(600_000 + sensor, ":return/sensor", 2 if sensor == 1 else sensor)
        fact(600_000 + sensor, ":return/receiver", receiver)

    for number in range(1, 4097):
        fact(800_000 + number, ":late/rank", number)
        fact(900_000 + number, ":late/owner", 800_000 + number)
        fact(900_000 + number, ":late/status", int(number == 4096))

    wide_id = 1 << 32
    fact(wide_id, ":wide/rank", -7)
    for number in range(128):
        fact(1_000_000 + number, ":wide/owner", wide_id)

(root / "manifest.edn").write_text(f"{{:facts {count} :schema {schema}}}\n")
