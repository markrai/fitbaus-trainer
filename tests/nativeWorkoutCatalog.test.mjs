import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { transformWorkoutData, getHrTargets } from "../dist/workoutData.js";
import { getPhase } from "../dist/workoutLogic.js";
import { generateNativeCatalog, nativeCatalogDocument, source, aerobicSource, destination } from "../scripts/generate-native-workout-catalog.mjs";

test("native catalog exactly matches the live Trainer template and prescription resolver", () => {
  const generated = generateNativeCatalog(readFileSync(source, "utf8"));
  assert.equal(readFileSync(destination, "utf8").replace(/\r\n/g, "\n"), generated);
  const workouts = generated.split("\n").filter(row => row.startsWith("W\t")).map(row => row.split("\t"));
  assert.deepEqual(workouts.map(row => row[1]), ["Monday", "Thursday", "Friday:A", "Friday:B", "Sunday", "Tuesday:bike-aerobic-base-v1", "Saturday:bike-aerobic-volume-v1"]);
  assert.deepEqual(workouts.map(row => row.slice(6).map(Number).reduce((a, b) => a + b, 0)), [2220, 2100, 2520, 2340, 2160, 4380, 6300]);
});

test("native catalog fails closed on invalid source targets and duplicate variant ids", () => {
  const raw = JSON.parse(readFileSync(source, "utf8"));
  const invalid = structuredClone(raw);
  invalid.weekly_plan.find(w => w.day === "Monday").warmup.target_hr_bpm = "unknown";
  assert.throws(() => generateNativeCatalog(JSON.stringify(invalid)), /Unsupported target/);
  const duplicate = structuredClone(raw);
  const friday = duplicate.weekly_plan.find(w => w.day === "Friday");
  friday.variants[1].id = friday.variants[0].id;
  assert.throws(() => generateNativeCatalog(JSON.stringify(duplicate)), /Duplicate native workout id/);
});

test("catalog timelines agree with actual Trainer ordinary runtime at every active second", () => {
  const raw = readFileSync(source, "utf8");
  const document = nativeCatalogDocument(raw, readFileSync(aerobicSource, "utf8"));
  const rows = readFileSync(destination, "utf8").trim().split(/\r?\n/).slice(1).map(row => row.split("\t"));
  for (const day of document.weekly_plan) {
    for (const workout of day.variants ?? [day]) {
      if (!workout.activities.includes("bike")) continue;
      const id = day.variants ? day.day + ":" + workout.id : day.day;
      const index = rows.findIndex(row => row[0] === "W" && row[1] === id);
      assert.ok(index >= 0, id);
      const end = rows.findIndex((row, i) => i > index && row[0] === "W");
      const phases = rows.slice(index + 1, end < 0 ? rows.length : end);
      const blocks = transformWorkoutData({ weekly_plan: [{ ...workout, day: day.day, variants: undefined }] }, 0)[day.day];
      const options = { day: day.day, hrTargets: getHrTargets()[day.day], vo2Protocol: null };
      const warm = blocks.warm * 60;
      const cooldown = warm + blocks.sustain * 60;
      const total = cooldown + blocks.cool * 60;
      for (let sec = 0; sec < total; sec++) {
        const actual = getPhase(sec, blocks, null, options);
        const expected = sec < warm
          ? phases.find(p => p[1] === "warmup" && p[6] !== "-" && sec >= Number(p[6]) && sec < Number(p[7])) ?? phases[0]
          : sec >= cooldown ? phases.at(-1)
          : phases.find(p => p[1] === "sustain" || p[1] !== "warmup" && p[1] !== "cooldown" &&
              p[6] !== "-" && sec >= Number(p[6]) && sec < Number(p[7]));
        assert.ok(expected, id + ":" + sec);
        assert.equal(actual.phaseId, expected[1], id + ":" + sec);
        assert.equal(actual.kind, expected[2], id + ":" + sec);
        assert.equal(actual.intervalIndex, expected[5] === "-" ? undefined : Number(expected[5]), id + ":" + sec);
        if (actual.phaseId !== "warmup") assert.equal(actual.detailName, expected[4] === "-" ? undefined : expected[4]);
        const endSec = sec < warm ? warm : sec >= cooldown ? total : expected[7] === "-" ? cooldown : Number(expected[7]);
        assert.equal(actual.timeLeft, endSec - sec, id + ":" + sec);
        assert.equal(actual.done, false);
      }
      assert.equal(getPhase(total, blocks, null, options).done, true);
    }
  }
});

test("native-only aerobic projection preserves canonical Trainer eligibility and phases", () => {
  const raw = readFileSync(source, "utf8");
  const original = JSON.parse(raw);
  const extension = readFileSync(aerobicSource, "utf8");
  const document = nativeCatalogDocument(raw, extension);
  for (const [day, minutes, name] of [["Tuesday", 60, "Aerobic Base"], ["Saturday", 90, "Long Aerobic Volume"]]) {
    const sourceDay = original.weekly_plan.find(w => w.day === day);
    const native = document.weekly_plan.find(w => w.day === day && w.variants?.[0]?.activities.includes("bike")).variants[0];
    assert.deepEqual(sourceDay.activities, ["elliptical"]);
    assert.equal(native.type, name);
    assert.equal(parseInt(native.main_set.duration_min, 10), minutes);
    assert.deepEqual(JSON.parse(JSON.stringify(native.main_set)), { ...sourceDay.main_set, is_sequence: false });
    assert.deepEqual(JSON.parse(JSON.stringify(native.warmup)), sourceDay.warmup);
    assert.deepEqual(JSON.parse(JSON.stringify(native.cooldown)), sourceDay.cooldown);
  }
  const invalid = JSON.parse(extension);
  invalid.routines[0].sourceDay = "Wednesday";
  assert.throws(() => nativeCatalogDocument(raw, JSON.stringify(invalid)), /Invalid native aerobic projection/);
  const duplicate = JSON.parse(extension);
  duplicate.routines[1] = duplicate.routines[0];
  assert.throws(() => nativeCatalogDocument(raw, JSON.stringify(duplicate)), /Invalid native aerobic projection/);
});
