# Similarity scan

A teacher checks one assignment for copied work. Spring compares every student's latest
submission, keeps the closest pairs, and asks OCS Intelligence (the school's self-hosted,
OpenAI-compatible models at `ocs.api.url`) about each pair with the teacher's own key.
Pages starts it from the Submissions page's Teacher Dashboard (Lessons tab, Check similarity).
HTTP walkthrough: [api/similarity.http](../api/similarity.http).

## Who may run it

Teachers and admins only (`ROLE_TEACHER`, `ROLE_ADMIN`), in `SecurityConfig` and again in
`SimilarityScanService` (`AssignmentAuthorizationService.isTeacherOrAdmin`). Assignment creators
and graders who are students get 403: a scan reads every student's work. Starting a scan also
passes `AiRequestGuard` (an allowed `Origin` and `X-Origin: client`), because it spends the
teacher's AI key.

## Steps (`SimilarityScanJob`)

1. **Latest work.** One submission per submitter: the highest `revision`, then the newest row. A
   group is one submitter, named by the group.
2. **Text.** `AssignmentAiGradingService.readSubmissionText`, the reader AI grading uses: a code
   submission's Gist holds only the runners the student selected, plus text answers. An
   unreadable submission is counted (`submissionsUnreadable`), not compared.
3. **Normalize** (`SimilarityText`): block, line and `#` comments, the reader's `--- file ---`
   headers and extra whitespace are removed, and the text is lowercased. Lines are kept so the
   side by side view stays readable.
4. **Prefilter** (`SimilarityPrefilter`): token 5-gram shingles and Jaccard similarity. Pairs at or
   above `similarity.prefilter-threshold` (0.3) are kept, most similar first, at most
   `similarity.max-ai-pairs` (40).
5. **AI** (`SimilarityAiJudge`): each kept pair goes to OCS Intelligence with the teacher's `ocs`
   key, asking for `{"similar": boolean, "score": 0-100, "reason": "<= 2 sentences"}`. Names are
   never sent. A reply that isn't that JSON skips the pair (`pairsSkipped`); only `similar: true`
   stores a `SimilarityFlagEntity`, with both names, revisions and compared texts as they were.
   A 401 or 403 from the provider stops the scan (`AI_KEY_REJECTED`); if every request fails it
   ends `AI_UNAVAILABLE`.

Scans run one at a time on `SimilarityScanRunner`'s background thread; one RUNNING scan per
assignment (an in-memory claim plus the RUNNING row). A scan still RUNNING at startup was cut
off by a restart and is marked FAILED `INTERRUPTED`. Nothing logs submission text or AI output.

## Routes

| Route | Answers |
| --- | --- |
| `POST /api/assignments/{id}/similarity/scan` | 202 `{scanId, status}`; 409 `SCAN_RUNNING` (with `scanId`) or `AI_KEY_REQUIRED`; 403; 404 `ASSIGNMENT_NOT_FOUND` |
| `GET /api/assignments/{id}/similarity` | 200 the latest scan with flags by score; 404 `NO_SCAN` |
| `GET /api/assignments/{id}/similarity/pairs/{flagId}` | 200 both compared texts; 404 `FLAG_NOT_FOUND` |

Refusals are `{code, error, scanId}`. Outcomes map to statuses only in
`SimilarityScanApiRestController.statusOf`.

## Tables

`similarity_scan` and `similarity_flag`, from `SimilarityScanTableInitializer` and
`SimilarityFlagTableInitializer` (ddl-auto is none).

Tests: `./mvnw test -Dtest='Similarity*Test,OcsIntelligenceProviderTest'`.
