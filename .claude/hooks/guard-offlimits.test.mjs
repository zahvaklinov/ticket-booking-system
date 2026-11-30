// Run from the repo root: node --test .claude/hooks/guard-offlimits.test.mjs
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, '..', '..');
const guard = path.join(here, 'guard-offlimits.mjs');

function run(tool, toolInput) {
  const r = spawnSync(process.execPath, [guard], {
    input: JSON.stringify({ tool_name: tool, tool_input: toolInput, cwd: root }),
    env: { ...process.env, CLAUDE_PROJECT_DIR: root },
    encoding: 'utf8',
  });
  assert.equal(r.status, 0, r.stderr);
  return r.stdout ? JSON.parse(r.stdout).hookSpecificOutput.permissionDecision : 'allow';
}

const mig = 'payment-service/src/main/resources/db/migration/V2__add_refund_submitted_at.sql.sql';
const cases = [
  // file tools
  ['Edit', { file_path: path.join(root, mig) }, 'deny'],
  ['Write', { file_path: path.join(root, 'event-service/src/main/resources/db/migration/V1__create_category_and_event_tables.sql') }, 'deny'],
  ['Write', { file_path: path.join(root, 'booking-service/src/main/resources/db/migration/V99__new_migration.sql') }, 'allow'],
  ['Edit', { file_path: path.join(root, 'booking-service/src/main/java/com/hari/bookingservice/seat/SeatRepository.java') }, 'ask'],
  ['Edit', { file_path: path.join(root, 'booking-service/src/main/java/com/hari/bookingservice/seathold/SeatHoldCreator.java') }, 'ask'],
  ['Edit', { file_path: path.join(root, 'booking-service/src/main/java/com/hari/bookingservice/seathold/SeatHoldService.java') }, 'ask'],
  ['Edit', { file_path: path.join(root, 'event-service/src/main/java/com/hari/eventservice/config/SecurityConfig.java') }, 'ask'],
  ['Write', { file_path: path.join(root, 'identity-service/src/main/java/com/hari/identityservice/jwt/NewThing.java') }, 'ask'],
  ['Edit', { file_path: path.join(root, 'payment-service/src/main/java/com/hari/paymentservice/webhook/StripeWebhookService.java') }, 'ask'],
  ['Edit', { file_path: path.join(root, '.claude/settings.json') }, 'ask'],
  ['Edit', { file_path: path.join(root, '.claude/hooks/guard-offlimits.mjs') }, 'ask'],
  ['Edit', { file_path: path.join(root, 'skills-lock.json') }, 'ask'],
  ['Edit', { file_path: 'booking-service\\src\\main\\java\\com\\hari\\bookingservice\\seat\\SeatRepository.java' }, 'ask'],
  ['Edit', { file_path: path.join(root, 'booking-service/src/main/java/com/hari/bookingservice/seathold/SeatHoldExpirer.java') }, 'allow'],
  ['Edit', { file_path: path.join(root, 'AGENTS.md') }, 'allow'],
  // shell
  ['Bash', { command: `git mv ${mig} payment-service/src/main/resources/db/migration/V2__x.sql` }, 'deny'],
  ['PowerShell', { command: 'Remove-Item payment-service\\src\\main\\resources\\db\\migration\\V3__add_payment_in_flight_index.sql' }, 'deny'],
  ['Bash', { command: "sed -i 's/a/b/' booking-service/src/main/java/com/hari/bookingservice/seat/SeatRepository.java" }, 'ask'],
  ['Bash', { command: 'echo x > .claude/settings.json' }, 'ask'],
  ['Bash', { command: 'git diff -- booking-service/src/main/java/com/hari/bookingservice/seat/SeatRepository.java 2>&1' }, 'allow'],
  ['Bash', { command: 'cat payment-service/src/main/resources/db/migration/V1__create_payment_schema.sql' }, 'allow'],
  ['PowerShell', { command: '.\\mvnw.cmd -B verify *> C:/tmp/verify.log' }, 'allow'],
  ['Bash', { command: 'git status --short' }, 'allow'],
  // other tools are never touched
  ['Read', { file_path: path.join(root, mig) }, 'allow'],
];

for (const [tool, ti, expected] of cases) {
  test(`${tool} ${ti.file_path || ti.command} -> ${expected}`, () => {
    assert.equal(run(tool, ti), expected);
  });
}
