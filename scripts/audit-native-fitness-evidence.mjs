import { createReadStream } from "node:fs";
import { createInterface } from "node:readline";
import { qualifyWorkoutResponseForPassiveFitness } from "../dist/fitnessRefinement.js";

if (process.argv.length !== 3) {
  console.error("Usage: node scripts/audit-native-fitness-evidence.mjs <verified workouts.ndjson>");
  process.exit(2);
}

const result = {
  workouts: 0,
  unknownOwner: 0,
  malformed: 0,
  phonePolicyQualified: 0,
  phonePolicyRejected: 0,
  reasons: {},
};

const count = (reason) => {
  result.reasons[reason] = (result.reasons[reason] ?? 0) + 1;
};
const owners = new Set();
for await (const line of createInterface({ input: createReadStream(process.argv[2], { encoding: "utf8" }), crlfDelay: Infinity })) {
  if (!line.trim()) continue;
  result.workouts++;
  let row;
  try {
    row = JSON.parse(line);
  } catch {
    result.malformed++;
    continue;
  }
  const summary = row?.summary;
  const owner = summary?.athlete_id;
  if (typeof owner !== "string" || !owner.trim()) {
    result.unknownOwner++;
    continue;
  }
  owners.add(owner);
  if (summary.external_session_id !== row.session_id) {
    result.phonePolicyRejected++;
    count("envelope_session_mismatch");
    continue;
  }
  const qualified = qualifyWorkoutResponseForPassiveFitness(summary, owner);
  if (qualified.qualified) result.phonePolicyQualified++;
  else {
    result.phonePolicyRejected++;
    for (const reason of qualified.rejectionReasons) count(reason);
  }
}
console.log(JSON.stringify({ ...result, distinctKnownOwners: owners.size,
  interpretation: "Phone policy only; not native machine provenance, linkage, raw sample consistency, or fitness promotion." }, null, 2));
if (result.malformed) process.exitCode = 1;
