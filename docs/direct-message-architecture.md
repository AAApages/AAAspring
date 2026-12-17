# Direct Message Architecture

`mvc/directmessages` is the private messaging backend shared by the Messages page and the
navbar notification bell. It keeps direct messages separate from group chat because a DM's
access rule is always "only the people in this conversation".

## Working parts

| Part | Classes | Role |
|---|---|---|
| HTTP API | `DirectMessageApiController` | Signed-in identity, HTTP status/body mapping, mentor rule responses. No repository access. |
| Service facade | `DirectMessageService` | Transaction boundary and stable public API used by controllers and other features. Delegates to the focused collaborators below. |
| Conversations | `DirectMessageConversationService` | Conversation listing, participant access checks (`Access`), and 1:1 conversation lookup/reuse with one repository query. |
| Messages | `DirectMessageMessageService` | History, sending, call records, editing, and soft deletion. |
| Reactions | `DirectMessageReactionService` | Add/remove reactions and post-commit reaction frames. |
| Rules | `DirectMessageRules` | Body/image validation, call-record protection, participant matching, deduplication, sender/deleted checks. |
| Read state | `DirectMessageReadTracker` | Read markers, unread summaries, "Seen" markers. |
| Search | `DirectMessageSearchService` | Search validation, candidate plain-text checks, excerpts. |
| Typing | `DirectMessageTypingService` | In-memory throttled typing signals and stop signals. |
| Realtime + push | `DirectMessageEvents` | STOMP message/status/reaction frames, after-commit delivery, and phone notifications. |
| Entities + repositories | `DirectMessage`, `DirectMessageConversation`, `DirectMessageReadState`, their JPA repositories | SQL persistence. Queries fetch conversation participants, message senders, and read-state people eagerly where the API always reads them. |
| Indexes | `DirectMessageTableInitializer` | Feature-owned startup initializer (like Calls, Help Desk, UI Builder) creating indexes for message history/latest lookups, 1:1 conversation lookup, conversation listing, and unread counts. |
| Realtime security | `DirectMessageTopicGuard` | Lets only participants subscribe to `/topic/dm/{id}` and `/topic/dm/{id}/status`; rejects wildcard, `/user/...`, and client topic SEND frames. |

The controller's primary constructor takes services only; a secondary constructor exists for older unit tests
that still wire repositories directly. New code should use the service constructor.

## Rules worth preserving

- Every route resolves the caller from the authenticated principal; the controller never trusts a client-supplied sender.
- Every conversation-scoped route checks the caller is a participant before loading or changing data.
- Starting, sending, editing, reacting, and typing ask `MentorRules.shareDirectMessages`; reading history, deleting your own message, marking read, and read state do not.
- `DirectMessageRules.validNewMessage` accepts an image with empty text, but requires text otherwise. Only Spring writes call records; a user cannot send, edit into, or change a call record.
- A deleted message is a tombstone: its row stays for ordering and read markers, its body/image are hidden, its reactions are removed after commit, and errors removing reactions are logged without undoing the delete.
- A message edit/delete/reaction/read outcome that the client expects (400/403/404/409) uses `noRollbackFor` so catching it in the controller doesn't poison the shared transaction.
- Live frames go out on `/topic/dm/{id}` for messages/edits/deletes/reactions and `/topic/dm/{id}/status` for typing/stopped-typing/read. Read and reaction frames wait for commit.
- Typing is in memory, not stored, and throttled per conversation/person.

## Routes

All routes are under `/api/dm` and require the login cookie.

| Method | Route | Purpose |
|---|---|---|
| GET | `/conversations` | The caller's conversations with other participants and unread counts. |
| POST | `/conversations` | Find/reuse a 1:1 conversation or create a new group conversation. |
| GET | `/unread` | Unread sender count for the bell plus counts by conversation. |
| GET | `/search?q=&conversationId=` | Search only the caller's conversations, newest matching messages first. |
| GET | `/conversations/{id}/messages` | Conversation history. |
| POST | `/conversations/{id}/messages` | Send `{body, image}` from the signed-in account. |
| PATCH | `/conversations/{id}/messages/{messageId}` | Edit your own message. |
| DELETE | `/conversations/{id}/messages/{messageId}` | Soft-delete your own message. |
| POST | `/conversations/{id}/read` | Move the caller's read marker to the newest message. |
| GET | `/conversations/{id}/read-state` | Other participants' read markers. |
| POST, DELETE | `/conversations/{id}/typing` | Start/stop typing signal (204, throttled). |
| GET | `/conversations/{id}/reactions` | Every reaction in the conversation. |
| PUT, DELETE | `/conversations/{id}/messages/{messageId}/reactions/{reaction}` | Add/remove the caller's reaction. |

## Performance notes

- Conversation listing, message history, search candidates, and read markers use `@EntityGraph` fetch joins instead of lazy per-row loads.
- `findOneToOne` finds a reusable direct thread in one query driven from the requester's participant rows, without loading a collection fetch or scanning all of a person's conversations. Callers that need the returned participants read them inside the transaction or load the conversation by id.
- `countUnreadBySender` joins the caller's read-state row once per conversation/message group rather than running a correlated subquery per message.
- `DirectMessageTableInitializer` creates `dm_*` indexes on `direct_message` and `direct_message_participants` for the hot paths; repeated startups and a missing table are tolerated.

## Tests

Run the package tests with `./mvnw test -Dtest='DirectMessage*Test'`. `DirectMessagePersistenceTest`
exercises the real JPQL/entity graphs against SQLite with Hibernate-generated tables, and
`DirectMessageTableInitializerTest` covers the idempotent index step. The socket tests also
cover the broker path with `DirectMessageTopicBrokerTest` and cookie identity with the
group chat socket tests listed in `docs/group-chat-architecture.md`.
