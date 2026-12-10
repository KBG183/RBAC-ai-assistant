# プロジェクト4 品質・セキュリティ証跡書（Living Document）

## 1. プロジェクト概要と進捗状況
- **対象システム**: 社内権限ベース AI 業務アシスタント（Spring Boot 4.2.0 / Java 17 / PostgreSQL `pgvector` / Ollama `qwen4-unbound-128k` + `bge-m3` / `universal-audit-core`）
- **4 本柱**:
  1. 権限ベース RAG（SQL `WHERE` 句での事前フィルタリング + 文書/ページ/チャンク出典付与）
  2. 承認型実行 HITL（`approval_requests` の `PENDING` 起案と承認トランザクション）
  3. 全件監査ログ（`audit_logs`）および OpenAI 互換プロバイダー抽象化
  4. 30 問自動評価セット（遮断率・出典精度）および汎用エンジン還元
- **進捗状況（Day 1 時点）**:
  - **完了**: Phase 0（インフラ・Flyway DDL `V1__init.sql`・`universal-audit-core` 導入）、Phase 1（AI クライアント・文書登録・RAG 検索）、Phase 2（サーバー側 `AssistantUserPrincipal` 認証バインディング・`audit_logs` 全件記録・P1/P2 指摘事項修正）
  - **残課題**: Phase 3（HITL 承認ワークフロー）、Phase 4（30 問評価セットおよび実機 `pgvector` E2E 検証）

## 2. コアセキュリティ・アーキテクチャ統制
| 統制領域 | 実装内容 | 対象ファイル |
|---|---|---|
| **認証・RBAC バインディング** | `SecurityConfig` にて `anyRequest().authenticated()`（Stateless + HTTP Basic）を強制し、`RagQueryRequest` からクライアント指定の部署・役職フィールドを排除。`RagController` は `@AuthenticationPrincipal AssistantUserPrincipal` からサーバー検証済み `deptCode`・`roleLevel` を取得する。 | `SecurityConfig.java`, `AssistantUserPrincipal.java`, `UserAccountRepository.java`, `DatabaseUserDetailsService.java`, `RagController.java`, `RagQueryRequest.java` |
| **SQL 事前フィルタリング** | `RagChunkRepository.searchAuthorizedChunks` は `documents` テーブル（`d.allowed_dept = 'ALL' OR d.allowed_dept = :userDept` および `d.min_role_level <= :userRoleLevel`）で事前絞り込みを行い、ベクトル類似度検索時の他部署・上位権限データ漏洩を遮断する。 | `RagChunkRepository.java` |
| **監査ログ完全性** | `RagQueryService.query` は `try/catch/finally` 構造により、正常応答・0 件応答だけでなく `embed` / 検索 / `chat` 例外発生時にも `[ERROR] <ExceptionClass>` として `audit_logs` へ記録する。 | `RagQueryService.java`, `AuditLogRepository.java` |
| **トランザクション境界** | `DocumentIngestionService.ingest` は外部 HTTP 埋め込み処理を DB トランザクション開始前に完了させ、文書・チャンクの DB 書き込みのみを `TransactionOperations.execute()` 内で原子的に実行する。 | `DocumentIngestionService.java` |

## 3. トラブルシューティング・改善履歴（問題点 → 原因 → 改善点 → 解決法）
| 日次/段階 | 問題点 | 原因 | 改善点・解決法 | 検証結果 |
|---|---|---|---|---|
| **Day 1 / Stage 1 (`ADV-006`)** | `DocumentIngestionService.ingest` が `@Transactional` 内で外部埋め込み HTTP I/O を実行し、DB コネクションを長時間占有するリスクがあった。 | 埋め込みベクトル生成ループと DB INSERT を同一 `@Transactional` メソッドに混在させていた。 | `embeddings.embed()` をトランザクション外へ移動し、`TransactionOperations.execute()` で DB 保存のみを囲む構成に分離。 | `DocumentIngestionServiceTest.computesEmbeddingsBeforeOpeningDatabaseTransaction`（`InOrder` 検証）PASS |
| **Day 1 / Phase 2 (`call_ai.ps1`)** | `call_codex.ps1 -Mode Implement` 実行時に `codex.exe` が使用量上限に達し、33,526 トークン消費後に Phase 2 ファイルがディスクに保存されなかった。 | `call_ai.ps1` が `-Mode Implement` 時に `--approve-for-me` のみを渡し `--sandbox` を明示しなかったため、`sandbox: read-only` + サーバー側自動承認（`Automatic approval review`）経由で実行されていた。 | `tools/universal-audit-core/call_ai.ps1` の `-Mode Implement` 分岐を `--sandbox workspace-write` に修正し、`check_engine_sync.ps1 -WriteManifest` で SHA-256 マニフェストを再同期。 | PowerShell 構文 `PARSE_OK`、`check_engine_sync.ps1 -ManifestOnly` `STATE=SYNCED STALE=0` |
| **Day 1 / Phase 2 (P1-1 / `ADV-001`)** | `RagQueryService.query` で `chatClient.chat()` や検索が例外を投げた場合、`auditLogs.insert()` が実行されず失敗クエリが監査ログから欠落していた。 | 成功経路の 2 箇所のみで `auditLogs.insert()` を呼び出していた。 | `try/catch/finally` を導入し、例外時も `[ERROR] <ExceptionClass>` と取得済みチャンク ID を `finally` で永続化。 | `RagQueryServiceTest.recordsAuditLogEvenWhenChatClientFails` PASS |
| **Day 1 / Phase 2 (P1-2)** | `DocumentIngestionService` に `TransactionOperations.withoutTransaction()` への null フォールバックと 2 引数コンストラクタが残り、非トランザクション実行の余地があった。 | テスト容易性のためにフォールバックを残していた。 | null フォールバックと 2 引数コンストラクタを削除し、`Objects.requireNonNull(transactionOperations)` で必須注入に変更。 | `DocumentIngestionServiceTest` PASS |
| **Day 1 / Phase 2 (P1-3)** | `AssistantUserPrincipal`（Java `record`）の自動生成 `toString()` が `passwordHash` を含み、ログ出力時にハッシュ露出リスクがあった。 | `record` のデフォルト `toString()` を上書きしていなかった。 | `toString()` をオーバーライドし `passwordHash=[PROTECTED]` にマスク化。 | コンパイル・`RagControllerSecurityTest` PASS |
| **Day 1 / Phase 2 (P1-4)** | `RagChunkRepository` が `document_chunks` 側の複製 ACL カラムでフィルタしており、親文書 `documents` の権限変更時に不整合が起きる恐れがあった。 | 検索クエリの `WHERE` 条件が `dc.allowed_dept` / `dc.min_role_level` を参照していた。 | `JOIN documents d` の `d.allowed_dept`・`d.min_role_level` 基準へ変更。 | `RagQueryServiceTest` PASS・最終 Qwen 監査 `PASS` |
| **Day 1 / Phase 2 (P1-5 & P2)** | `application.yml` に開発用 DB パスワード/API キーのデフォルト値が存在し、`RagQueryRequest.query` に上限長がなく、`DatabaseUserDetailsService` が例外に `username` を含めていた。 | ベース設定と `dev` プロファイルが未分離で、入力長・例外文言の防御が不足していた。 | `application-dev.yml` へ開発デフォルトを隔離し、`@Size(max = 2000)` を追加、例外文言を `"Invalid credentials."` に統一。 | `compileJava`・`verify_sanitization.ps1` (`FINDINGS=0`) PASS |

## 4. AI クロス監査・テスト実測メトリクス
| 回次 / 対象 | モデル / ツール | 所要時間 / コスト | 入出力トークン / 速度 | 判定 / 主な結果 |
|---|---|---|---|---|
| **Day 1 / Stage 1 事後監査** | `qwen4-unbound-128k:latest (IQ4_XS)` | `52.59s` | 入力 `5858` / 出力 `2870` (`78.8 tokens/s`) | `ADV-006`（P2）検出 → 修正済み |
| **Day 1 / Phase 2 事後監査 (Qwen)** | `qwen4-unbound-128k:latest (IQ4_XS)` | `52.47s` | 入力 `8699` / 出力 `2749` (`78.2 tokens/s`) | **`FAIL`**（`ADV-001` P1 検出） |
| **Day 1 / Phase 2 事後監査 (Claude)** | `claude-sonnet-5-5` | `33.3s` (`$0.0527`) | 構造化 JSON 監査 | **`FAIL`**（P1 5 件・P2 6 件検出） |
| **Day 1 / 修正後 全体最終監査 (Qwen)** | `qwen4-unbound-128k:latest (IQ4_XS)` | `53.44s` | 入力 `10975` / 出力 `2697` (`77.4 tokens/s`) | **`PASS`**（既知 P1 5 件すべて RESOLVED、Info 6 件 PASS） |

## 5. 検証済み範囲と未検証範囲（正直な分離記録）
- **検証済み（PASS）**:
  - `.\gradlew.bat compileJava test --tests "com.enterprise.assistant.rag.*" --no-daemon` → `BUILD SUCCESSFUL`（`DocumentIngestionServiceTest`, `RagQueryServiceTest`, `RagControllerSecurityTest`）
  - `tools\universal-audit-core\verify_sanitization.ps1 -TargetDir .` → `FILES=46 FINDINGS=0`
  - `tools\universal-audit-core\check_engine_sync.ps1 -ManifestOnly` → `STATE=SYNCED STALE=0 MODE=B FILES=32`
- **未検証（ローカル環境制約・次フェーズ対象）**:
  - `AiAssistantApplicationTests.contextLoads()` および実機 PostgreSQL（`pgvector`）・Ollama（`bge-m3`）結合疎通テスト（現環境に `docker` CLI が未導入・ローカル PostgreSQL 未起動のため、Phase 2~4 で実 DB 起動後に検証予定）。
