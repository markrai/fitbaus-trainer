import { createHash } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { resolve } from "node:path";
import { parseWorkoutTemplateDocument } from "../dist/workoutTemplate.js";
import { transformWorkoutData, getHrTargets } from "../dist/workoutData.js";
import { resolveWorkoutPrescription } from "../dist/workoutPrescription.js";

export const source = new URL("../data.json", import.meta.url);
export const aerobicSource = new URL("../equipment-bridges/proform-smart-power-10/native-workout-aerobic.json", import.meta.url);
export const destination = new URL("../equipment-bridges/proform-smart-power-10/native/workout-core/src/main/resources/fitbaus/workout/catalog-v1.tsv", import.meta.url);

export function nativeCatalogDocument(raw, aerobicRaw) {
  const document = parseWorkoutTemplateDocument(JSON.parse(raw));
  const extension = JSON.parse(aerobicRaw);
  if (extension.schemaVersion !== 1 || !Array.isArray(extension.routines) || extension.routines.length !== 2) {
    throw new Error("Unsupported native aerobic projection");
  }
  const approved = new Map([
    ["Tuesday", { id: "bike-aerobic-base-v1", intent: "aerobic_base", name: "Aerobic Base" }],
    ["Saturday", { id: "bike-aerobic-volume-v1", intent: "aerobic_volume", name: "Long Aerobic Volume" }],
  ]);
  const seen = new Set();
  const additions = extension.routines.map(entry => {
    const expected = approved.get(entry.sourceDay);
    const matching = document.weekly_plan.filter(day => day.day === entry.sourceDay);
    const original = matching[0];
    if (!expected || entry.id !== expected.id || entry.name !== expected.name ||
        seen.has(entry.sourceDay) || matching.length !== 1 || original.variants ||
        original.intent !== expected.intent || original.activities.length !== 1 ||
        original.activities[0] !== "elliptical" || !original.warmup || !original.cooldown ||
        !original.main_set?.duration_min || original.main_set.intervals ||
        original.main_set.intensity_id !== "aerobic_base") {
      throw new Error("Invalid native aerobic projection");
    }
    seen.add(entry.sourceDay);
    return { day: entry.sourceDay, variants: [{ ...original, id: entry.id, type: entry.name, activities: ["bike"] }] };
  });
  return { weekly_plan: [...document.weekly_plan, ...additions] };
}

export function generateNativeCatalog(raw, aerobicRaw = readFileSync(aerobicSource, "utf8")) {
  const normalized = raw.replace(/\r\n/g, "\n");
  const normalizedAerobic = aerobicRaw.replace(/\r\n/g, "\n");
  const document = nativeCatalogDocument(normalized, normalizedAerobic);
  const digest = createHash("sha256").update(normalized + "\n" + normalizedAerobic, "utf8").digest("hex");
  const rows = [["FITBAUS_NATIVE_CATALOG", 1, "legacy-hr-target-resolver", 1, digest]];
  const ids = new Set();
  for (const day of document.weekly_plan) {
    for (const workout of day.variants ?? [day]) {
      if (!workout.activities.includes("bike")) continue;
      if (day.variants && !workout.id) throw new Error("Bike variant must have a stable id");
      const id = day.variants ? day.day + ":" + workout.id : day.day;
      if (ids.has(id)) throw new Error("Duplicate native workout id: " + id);
      ids.add(id);
      const blocks = transformWorkoutData({ weekly_plan: [{ ...workout, day: day.day, variants: undefined }] }, 0)[day.day];
      if (!blocks || ![blocks.warm, blocks.sustain, blocks.cool].every(v => Number.isSafeInteger(v * 60) && v > 0)) {
        throw new Error("Unsupported workout blocks: " + id);
      }
      const prescription = resolveWorkoutPrescription({
        workoutSelector: day.day, blocks, hrTargets: getHrTargets()[day.day],
        resolvedAt: "2024-01-01T00:00:00.000Z",
      });
      if (prescription.schemaVersion !== 1 || prescription.resolver.id !== "legacy-hr-target-resolver" ||
          prescription.resolver.version !== 1) throw new Error("Unqualified resolver version");
      rows.push(["W", id, day.day, day.variants ? workout.id : "-", workout.type, workout.intent,
        blocks.warm * 60, blocks.sustain * 60, blocks.cool * 60]);
      for (const p of prescription.phases) {
        const target = p.expectedHeartRate;
        if (!p.intensityId || p.displayTargetHrBpm == null || !target ||
            !Number.isInteger(target.min) || !Number.isInteger(target.max) ||
            target.min < 0 || target.max > 250 || target.min > target.max ||
            p.source !== "legacy_fallback" || p.quality !== "unverified" ||
            p.explanationCode !== "legacy_target_hr_bpm") throw new Error("Unsupported target: " + id);
        rows.push(["P", p.phaseId, p.kind, p.intensityId, p.detailName ?? "-", p.intervalIndex ?? "-",
          p.activeStartSec ?? "-", p.activeEndSec ?? "-", p.displayTargetHrBpm, target.min, target.max]);
      }
    }
  }
  if (!ids.size) throw new Error("Empty native bike catalog");
  return rows.map(row => row.map(value => {
    const field = String(value);
    if (!field || /[\t\r\n]/.test(field)) throw new Error("Unsupported catalog field");
    return field;
  }).join("\t")).join("\n") + "\n";
}

if (process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1])) {
  writeFileSync(destination, generateNativeCatalog(readFileSync(source, "utf8")), "utf8");
}
