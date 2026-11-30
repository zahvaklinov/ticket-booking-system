// PreToolUse guard for the owner's off-limits areas (see AGENTS.md "Policy").
// Reads the hook payload on stdin; prints a permission decision as JSON, or nothing to allow.
// - Existing Flyway migrations: deny (new migration files are allowed).
// - Seat-claim core, security/JWT/webhook code, this guard and skills-lock.json: ask the owner.
// File tools are matched exactly; shell commands are matched heuristically
// (a protected path plus a write verb in the same command).
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';

const MIGRATION = /^[^/]+-service\/src\/main\/resources\/db\/migration\/v[^/]*$/;

const ASK_RULES = [
  { re: /^booking-service\/src\/main\/java\/com\/hari\/bookingservice\/seat\/seatrepository\.java$/, why: 'seat-claim core (conditional UPDATE)' },
  { re: /^booking-service\/src\/main\/java\/com\/hari\/bookingservice\/seathold\/seathold(creator|service)\.java$/, why: 'seat-claim core (hold creation / idempotency recovery)' },
  { re: /^[^/]+-service\/src\/main\/java\/com\/hari\/[^/]+\/config\/securityconfig\.java$/, why: 'security configuration' },
  { re: /^identity-service\/src\/main\/java\/com\/hari\/identityservice\/jwt\//, why: 'JWT issuing/validation' },
  { re: /^payment-service\/src\/main\/java\/com\/hari\/paymentservice\/webhook\//, why: 'Stripe webhook verification' },
  { re: /^\.claude\/settings\.json$/, why: 'the off-limits guard configuration' },
  { re: /^\.claude\/hooks\//, why: 'the off-limits guard itself' },
  { re: /^skills-lock\.json$/, why: 'BMad skills lockfile (change it only via bmad update)' },
];

// Fragments used to spot protected paths inside shell commands (lower-case, forward slashes).
const SHELL_MIGRATION = /db\/migration\/v[^\s'"]*/;
const SHELL_ASK = [
  ['seatrepository.java', 'seat-claim core'],
  ['seatholdcreator.java', 'seat-claim core'],
  ['seatholdservice.java', 'seat-claim core'],
  ['securityconfig.java', 'security configuration'],
  ['identityservice/jwt/', 'JWT issuing/validation'],
  ['paymentservice/webhook/', 'Stripe webhook verification'],
  ['.claude/settings.json', 'the off-limits guard configuration'],
  ['.claude/hooks/', 'the off-limits guard itself'],
  ['skills-lock.json', 'BMad skills lockfile'],
];
const SHELL_WRITE = /(^|[\s;&|(])(rm|mv|cp|tee|truncate|touch|del|erase|ren|move|sed\s+-i|perl\s+-p?i|set-content|add-content|out-file|remove-item|move-item|rename-item|copy-item|new-item|clear-content|git\s+(mv|rm|checkout|restore|reset|apply|stash))\b|(^|[^0-9&])>{1,2}(?!&)/;

const FILE_TOOLS = new Set(['Edit', 'Write', 'MultiEdit', 'NotebookEdit']);
const SHELL_TOOLS = new Set(['Bash', 'PowerShell']);

function decide(decision, reason) {
  process.stdout.write(JSON.stringify({
    hookSpecificOutput: {
      hookEventName: 'PreToolUse',
      permissionDecision: decision,
      permissionDecisionReason: `${reason} Owner policy in AGENTS.md; stop and ask the owner instead of working around it.`,
    },
  }));
  process.exit(0);
}

function relToRoot(root, filePath) {
  const abs = path.resolve(root, filePath);
  return path.relative(root, abs).split(path.sep).join('/').toLowerCase();
}

const input = JSON.parse(readFileSync(0, 'utf8') || '{}');
const tool = input.tool_name;
const ti = input.tool_input || {};
const root = process.env.CLAUDE_PROJECT_DIR || input.cwd || process.cwd();

if (FILE_TOOLS.has(tool)) {
  const target = ti.file_path || ti.notebook_path;
  if (!target) process.exit(0);
  const rel = relToRoot(root, target);
  if (MIGRATION.test(rel) && existsSync(path.resolve(root, target))) {
    decide('deny', `${rel} is an applied Flyway migration and is immutable; add the next V<n>__*.sql instead.`);
  }
  for (const r of ASK_RULES) {
    if (r.re.test(rel)) decide('ask', `${rel} is off limits without the owner's approval (${r.why}).`);
  }
  process.exit(0);
}

if (SHELL_TOOLS.has(tool)) {
  const cmd = String(ti.command || '').replace(/\\/g, '/').toLowerCase();
  if (!SHELL_WRITE.test(cmd)) process.exit(0);
  if (SHELL_MIGRATION.test(cmd)) {
    decide('deny', 'This command appears to modify an applied Flyway migration (db/migration/V*), which is immutable; add a new V<n>__*.sql instead.');
  }
  for (const [frag, why] of SHELL_ASK) {
    if (cmd.includes(frag)) decide('ask', `This command appears to modify an off-limits file (${why}).`);
  }
}
process.exit(0);
