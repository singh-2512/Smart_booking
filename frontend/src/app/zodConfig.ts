import { z } from 'zod';

// Zod 4 compiles object parsers with `new Function` unless `jitless` is set, and probes for it
// when each schema is created. The Content Security Policy (SEC-14) has no 'unsafe-eval', so the
// probe would fail and be reported as a CSP violation on every page. Imported first in main.tsx,
// before any module that defines a schema; the interpreted parser is fast enough for form input.
z.config({ jitless: true });
