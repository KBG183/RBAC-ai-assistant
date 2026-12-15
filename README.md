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
4. **自動評価および実機 E2E 基盤（Phase 5\~6-3 実装・検証済み）**:
   - **30問自動評価セット**: 権限外文書の遮断率および根拠整合性を検証する `rag_eval_dataset_30.json`、`RagEvaluationCli`、`EvalReportFormatter`、Gradle `runRagEval` タスクを実装済みです。
   - **実機 E2E・同時競合・クロス監査（Phase 6-1\~6-3 完了）**: 実機 PostgreSQL（`pgvector`）+ Ollama（`bge-m3` / `qwen4-unbound-128k`）による `LivePgvectorOllamaE2ETest`（`./gradlew liveE2eTest` / `RUN_LIVE_E2E=true`）、同時承認競合テスト `ApprovalConcurrencyIntegrationTest`（`RUN_CONCURRENCY_TESTS=true` または `CI=true`）、および `Qwen + Codex` クロス監査を完了しています。

---

## 2. 技術スタック

| 区分 | 技術・バージョン |
|---|---|
| Language / Framework | Java 17, Spring Boot 4.2.0 |
| Database / Vector | PostgreSQL 16 (`pgvector`), Flyway, Spring Data JPA / JdbcClient |
| Security | Spring Security (`BCryptPasswordEncoder`, Stateless HTTP Basic) |
| AI / Embedding | OpenAI 互換 REST (`qwen4-unbound-128k`, `bge-m3` 1024次元) |
| QA / Audit Engine | `universal-audit-core`, JUnit 5, Gradle (`verifyZeroKorean`, `verifySanitization`) |

---

## 3. 主要 REST エンドポイント

| Method | Path | 概要 | 主な権限・検証 |
|---|---|---|---|
| `POST` | `/api/rag/query` | 権限フィルタ適用 RAG 問い合わせ | HTTP Basic 認証必須、部署・職級で事前絞り込み |
| `POST` | `/api/approvals` | HITL 承認ドラフト（`PENDING`）起案 | 認証必須、JSON オブジェクト payload 検証 |
| `GET` | `/api/approvals/{id}` | 承認リクエスト詳細照会 | 起案者本人または `roleLevel >= 20` のみ閲覧可 |
| `POST` | `/api/approvals/{id}/approve` | 承認および業務アクション実行 | `roleLevel >= 20`・起案者本人不可・二重承認防止 |
| `POST` | `/api/approvals/{id}/reject` | 却下および監査ログ記録 | `roleLevel >= 20`・起案者本人不可・`PENDING` のみ遷移可 |

---

## 4. ローカル環境セットアップおよび検証コマンド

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

## 5. ガバナンスおよび品質ゲート

- 最上位規約: [GEMINI.md](GEMINI.md)
- エージェント運用・5層検証規約: [AGENTS.md](AGENTS.md)
- 開発計画書: [docs/PROJECT_PLAN.md](docs/PROJECT_PLAN.md)
- 日次監査証跡レポート（要約版）: [docs/EVIDENCE_REPORT.md](docs/EVIDENCE_REPORT.md)
- 詳細品質・セキュリティ証跡書（全件ログ）: [docs/EVIDENCE_REPORT_DETAILED.md](docs/EVIDENCE_REPORT_DETAILED.md)
