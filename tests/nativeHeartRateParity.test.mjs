import assert from "node:assert/strict";
import fs from "node:fs";
import test from "node:test";
import { parseHeartRateMeasurement } from "../dist/platform/heartRateMeasurement.js";

const rows = fs.readFileSync(new URL("../test-fixtures/native-workouts/heart-rate/v1/measurements.tsv", import.meta.url), "utf8").trim().split(/\r?\n/);
for (const row of rows) {
  const [id, hex, bpm, flags, energy, rr, optionalError] = row.split("\t");
  test("native HR reference: " + id, () => {
    const input = new DataView(Uint8Array.from(hex.split(" ").map(v => parseInt(v, 16))).buffer);
    if (bpm === "ERROR") {
      assert.throws(() => parseHeartRateMeasurement(input), /Invalid/);
      return;
    }
    const m = parseHeartRateMeasurement(input);
    assert.equal(m.bpm, Number(bpm));
    assert.equal(m.flags, Number(flags));
    assert.equal(m.energyExpendedKj, energy === "-" ? undefined : Number(energy));
    assert.deepEqual(m.rrIntervalsMs, rr === "-" ? [] : rr.split(",").map(Number));
    assert.equal(m.optionalFieldError, optionalError === "-" ? undefined : optionalError);
  });
}
