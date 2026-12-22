# Enterprise RBAC AI Assistant（社内権限ベース AI 業務アシスタント）

Spring Boot 4.2（Java 17）+ PostgreSQL（`pgvector`）+ Ollama（`bge-m3` / `qwen4-unbound-128k`）で構成された、**権限分離・承認ワークフロー（HITL）・全件監査ログ**を備えたエンタープライズ向け RAG 業務アシスタントです。

---

## 1. コア機能（4本の柱）

1. **権限ベース RAG（RBAC Pre-Filtering）**:
   - HTTP Basic 認証された `AssistantUserPrincipal` から部署（`dept`）と職級（`role_level`）をサーバー側で取得し、リクエストDTO由来の権限偽装を遮断します。
   - ベクトル類似度検索（`document_chunks` ⇔ `documents`）の SQL `WHERE` 句段階で閲覧権限のない文書を除外し、回答には参照文書とページ出典を付与します。
2. **承認型実行（Human-in-the-Loop / HITL）**:
   - AI が業務アクションを即時確定せず、`approval_requests` に承認待ちドラフトを生成し、同一部署の承認者（`role_level >= 20`）または全社承認権限者（`role_level >= 30` / `ALL` 部署）の明示的承認後にのみ反映します。
3. **監査ログおよびモデル抽象化**:
   - `audit_logs` テーブルに質問者・検索チャンクID・回答・エラー種別を全件記録（例外発生時も `finally` 経路で欠損なく記録）します。
   - OpenAI 互換インターフェース（`ChatClient` / `EmbeddingClient`、実装: `OpenAiCompatibleChatClient` / `OpenAiCompatibleEmbeddingClient`）により、設定値のみでローカル Ollama と商用 API を切り替え可能です。
4. **自動評価および実機 E2E 基盤（Phase 5\~6-5 実装・検証済み / v1.0 基準線確定）**:
   - **30問自動評価セット**: 権限外文書の遮断率および根拠整合性を検証する `rag_eval_dataset_30.json`、`RagEvaluationCli`、`EvalReportFormatter`、Gradle `runRagEval` タスクを実装済みです。
   - **実機 E2E・同時競合・クロス監査（Phase 6-1\~6-5 完了）**: 実機 PostgreSQL（`pgvector`）+ Ollama（`bge-m3` / `qwen4-unbound-128k`）による `LivePgvectorOllamaE2ETest`（`./gradlew liveE2eTest` / `RUN_LIVE_E2E=true`）、同時承認競合テスト `ApprovalConcurrencyIntegrationTest`（`RUN_CONCURRENCY_TESTS=true` または `CI=true`）、および `Qwen + Codex` クロス監査を完了しています。

---

## 2. システム構成フロー（要求 → RBAC → pgvector → HITL）

```mermaid
flowchart LR
    U["Client Request (HTTP Basic)"] --> S["Spring Security (AssistantUserPrincipal)"]
    S --> G["PromptInjectionGuard & Input Validation"]
    G --> E["EmbeddingClient (bge-m3 / OpenAI互換)"]
    E --> R["RagChunkRepository (RBAC SQL WHERE Pre-Filter + pgvector)"]
    R --> C["ChatClient (qwen4-unbound-128k / OpenAI互換)"]
    C --> A["AuditLogRepository (finally 全件・失敗経路記録)"]
    C -->|"承認が必要 (Draft)"| H["ApprovalController / ApprovalService (PENDING -> APPROVED / REJECTED)"]
    H --> X["ApprovalActionExecutor + AuditLog (同一トランザクション)"]
```

---

## 3. 技術スタック

| 区分 | 技術・バージョン |
|---|---|
| Language / Framework | Java 17, Spring Boot 4.2.0 |
| Database / Vector | PostgreSQL 16 (`pgvector`), Flyway, Spring Data JPA / JdbcClient |
| Security | Spring Security (`BCryptPasswordEncoder`, Stateless HTTP Basic) |
| AI / Embedding | OpenAI 互換 REST (`qwen4-unbound-128k`, `bge-m3` 1024次元) |
| QA / Audit Engine | `universal-audit-core`, JUnit 5, Gradle (`verifyZeroKorean`, `verifySanitization`) |

---

## 4. 主要 REST エンドポイントおよび入出力 JSON 例

| Method | Path | 概要 | 主な権限・検証 |
|---|---|---|---|
| `POST` | `/api/rag/query` | 権限フィルタ適用 RAG 問い合わせ | HTTP Basic 認証必須、部署・職級で事前絞り込み |
| `POST` | `/api/rag/documents/upload` | 管理者向け文書アップロード・分割・埋め込み登録 | `ROLE_ADMIN` 必須、`1 MiB` バイト上限（`DocumentChunker` 既定 `100` チャンク × `800` 文字・重複 `100` 文字により実効テキスト上限は約 `70,100` 文字）、厳格 UTF-8・失敗監査 `REQUIRES_NEW` |
| `POST` | `/api/approvals` | HITL 承認ドラフト（`PENDING`）起案 | 認証必須、JSON オブジェクト `payload` 検証、同一トランザクション監査ログ記録 |
| `GET` | `/api/approvals/{id}` | 承認リクエスト詳細照会 | 起案者本人、または同一部署 `roleLevel >= 20`（`roleLevel >= 30` / `ALL` は全社）のみ閲覧可 |
| `POST` | `/api/approvals/{id}/approve` | 承認および業務アクション実行 | `roleLevel >= 20`・起案者本人不可・`FOR UPDATE` + `PENDING` 条件による二重承認防止 |
| `POST` | `/api/approvals/{id}/reject` | 却下および監査ログ記録 | `roleLevel >= 20`・起案者本人不可・`FOR UPDATE` + `PENDING` のみ遷移可 |

### 4.1 RAG 問い合わせ (`POST /api/rag/query`)

**リクエスト (`RagQueryRequest`)**:

```json
{
  "query": "有給休暇の繰越上限と申請期限を教えてください。",
  "topK": 5
}
```

**レスポンス (`200 OK` / `RagQueryResponse`)**:

```json
{
  "answer": "就業規則第12条に基づき、有給休暇の繰越上限は20日です。",
  "citations": [
    {
      "documentTitle": "人事・労務規程 2026年版",
      "pageNumber": 12,
      "chunkId": 104,
      "documentId": 3,
      "sourcePath": "hr/labor_policy_2026.pdf",
      "relevanceScore": 0.912,
      "excerpt": "第12条（年次有給休暇の繰越）..."
    }
  ]
}
```

**エラーレスポンス例 (`400 Bad Request` / `RagController.ErrorResponse`)**:

```json
{
  "code": "PROMPT_INJECTION_REJECTED",
  "message": "Potential prompt injection detected."
}
```

### 4.2 HITL 承認ドラフト起案・承認 (`POST /api/approvals`, `POST /api/approvals/{id}/approve`)

**起案リクエスト (`CreateApprovalDraftRequest`)**:

```json
{
  "actionType": "LEAVE_REQUEST",
  "payload": "{\"days\": 2, \"reason\": \"年次有給休暇申請\"}"
}
```

**起案レスポンス (`201 Created` / `ApprovalRequest`)**:

```json
{
  "id": 1,
  "requesterId": 101,
  "actionType": "LEAVE_REQUEST",
  "payload": "{\"days\": 2, \"reason\": \"年次有給休暇申請\"}",
  "status": "PENDING",
  "reviewerId": null,
  "reviewComment": null,
  "createdAt": "2026-12-16T13:00:00+09:00",
  "reviewedAt": null
}
```

**承認リクエスト (`ApprovalDecisionRequest`)**:

```json
{
  "comment": "所属部署規定に適合しているため承認します。"
}
```

**承認レスポンス (`200 OK` / `ApprovalRequest`)**:

```json
{
  "id": 1,
  "requesterId": 101,
  "actionType": "LEAVE_REQUEST",
  "payload": "{\"days\": 2, \"reason\": \"年次有給休暇申請\"}",
  "status": "APPROVED",
  "reviewerId": 201,
  "reviewComment": "所属部署規定に適合しているため承認します。",
  "createdAt": "2026-12-16T13:00:00+09:00",
  "reviewedAt": "2026-12-16T13:05:00+09:00"
}
```

---

## 5. 30問自動評価サマリー (`./gradlew runRagEval`)

`src/main/resources/eval/rag_eval_dataset_30.json` を用いた決定的 RBAC・出典評価の結果です（`mode="in-memory-rbac"`、実 DB・実 LLM レイテンシは含みません）。

| 評価指標 | 計測値 | 備考 |
|---|---:|---|
| 総ケース数 / 合格 / 失敗 | `30 / 30 / 0` | `DEPT_ISOLATION` `10/10`、`ROLE_ISOLATION` `10/10`、`CITATION_ACCURACY` `10/10` |
| 権限外文書遮断率（Unauthorized Block Rate） | `100.00%` | 部署・職級外の参照遮断 |
| 根拠出典一致率（Citation Accuracy） | `100.00%` | 期待文書・ページ・チャンクの一致率 |
| 平均レイテンシ / 監査ログ件数 | `2.97ms` / `30` 件 | `build/reports/rag-eval/rag_eval_report.md` 出力（`in-memory-rbac` 計測値） |

> 実機 PostgreSQL（`pgvector`）+ Ollama（`bge-m3` / `qwen4-unbound-128k`）を用いた結合 E2E 検証は `./gradlew liveE2eTest`（`RUN_LIVE_E2E=true`）で別途実施します。

---

## 6. ローカル環境セットアップおよび検証コマンド

起動前に必須環境変数を設定してください（`application.yml` / `application-dev.yml` / `docker-compose.yml` に固定パスワードは含まれていません）。

```bash
# 必須環境変数の設定例（PowerShell の場合は $env:POSTGRES_PASSWORD="..."）
export POSTGRES_PASSWORD="your-local-dev-password"
export AI_API_KEY="ollama"

# 1. PostgreSQL (pgvector) コンテナ起動
docker compose up -d

# 2. 開発プロファイルで起動（application-dev.yml 利用）
./gradlew bootRun --args="--spring.profiles.active=dev"

# 3. 決定論的ゲート実行（コンパイル・単体テスト・Zero-Korean・サニタイズ検証）
./gradlew check

# 4. DB統合テスト（@Tag("db"): コンテキスト起動・リポジトリ・同時承認競合テスト）の実行
./gradlew integrationTest -PwithDbTests

# 5. ローカルGitフックの有効化（pre-commit / commit-msg ゲート）
git config core.hooksPath .githooks
```

> **補足（サブモジュール構成について）**: `.gitmodules` の `tools/universal-audit-core` はローカル品質監査用の非公開サブモジュールです。外部環境からクローンする場合、サブモジュールを取得しなくても `./gradlew check`、テスト実行およびアプリケーション起動に影響はありません。

---

## 7. ガバナンスおよび品質ゲート

- 最上位規約: [GEMINI.md](GEMINI.md)
- エージェント運用・5層検証規約: [AGENTS.md](AGENTS.md)
- 開発計画書: [docs/PROJECT_PLAN.md](docs/PROJECT_PLAN.md)
- 日次監査証跡レポート（要約版）: [docs/EVIDENCE_REPORT.md](docs/EVIDENCE_REPORT.md)
- 詳細品質・セキュリティ証跡書（全件ログ）: [docs/EVIDENCE_REPORT_DETAILED.md](docs/EVIDENCE_REPORT_DETAILED.md)
