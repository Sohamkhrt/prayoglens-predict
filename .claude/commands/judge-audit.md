Act as a hostile Senior Staff Engineer judging a hackathon submission. Audit the entire repo for:
1. Any login wall, required API key, or network call that breaks offline mode.
2. Any mismatch between README claims and actual code/tests.
3. Missing accessibility labels, color contrast issues, or unhandled permission denials.
4. Any leftover debug logs, hardcoded absolute paths, or uncommitted generated artifacts.
Output a severity-ranked fix list (P0 Blocker / P1 Polish) and fix all P0 items immediately.
