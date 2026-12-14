# プロジェクト4 品質・セキュリティ証跡書（Living Document）

## 1. プロジェクト概要と進捗状況
- **対象システム**: 社内権限ベース AI 業務アシスタント（Spring Boot 4.2.0 / Java 17 / PostgreSQL `pgvector` / Ollama `qwen4-unbound-128k` + `bge-m3` / `universal-audit-core`）
- **4 本柱**:
  1. 権限ベース RAG（SQL `WHERE` 句での事前フィルタリング + 文書/ページ/チャンク出典付与）
  2. 承認型実行 HITL（`approval_requests` の `PENDING` 起案と承認トランザクション）
  3. 全件監査ログ（`audit_logs`）および OpenAI 互換プロバイダー抽象化
  4. 30 問自動評価セット（遮断率・出典精度）および汎用エンジン還元
- **進捗状況（Day 4 時点）**:
  - **完了**: Phase 0（インフラ・Flyway DDL `V1__init.sql`・`universal-audit-core` 導入）、Phase 1（AI クライアント・文書登録・RAG 検索・堅牢化補完）、Phase 2（サーバー側 `AssistantUserPrincipal` 認証バインディング・`audit_logs` 全件記録）、Phase 3（HITL 承認ワークフロー：`approval_requests` 状態機械・起案者/承認者分離・悲観ロック・原子監査記録、CI 向け `pgvector` 実 DB 統合テスト追加）、Phase 4（Day 3: プロファイル切替 `ollama`/`openai`、`PromptInjectionGuard`、出典ページ・引用メタデータ整備）、Phase 5-1（Day 4: 30 問構造化評価データセット `rag_eval_dataset_30.json`・`EvalDatasetLoader`・`RagEvaluationRunner` 実装および単体テスト構築）
  - **残課題**: Phase 5-2（Day 5: 30 問ベンチマーク計測・`universal-audit-core` ルールパック還元）、Phase 6（Day 6\~10: 実機 `pgvector` + `bge-m3` E2E 検証・全数クロス監査・最終証跡確定）

## 2. コアセキュリティ・アーキテクチャ統制
| 統制領域 | 実装内容 | 対象ファイル |
|---|---|---|
| **認証・RBAC バインディング** | `SecurityConfig` にて `anyRequest().authenticated()`（Stateless + HTTP Basic）を強制し、`RagQueryRequest` からクライアント指定の部署・役職フィールドを排除。`RagController` は `@AuthenticationPrincipal AssistantUserPrincipal` からサーバー検証済み `deptCode`・`roleLevel` を取得する。 | `SecurityConfig.java`, `AssistantUserPrincipal.java`, `UserAccountRepository.java`, `DatabaseUserDetailsService.java`, `RagController.java`, `RagQueryRequest.java` |
| **SQL 事前フィルタリング** | `RagChunkRepository.searchAuthorizedChunks` は `documents` テーブル（`d.allowed_dept = 'ALL' OR d.allowed_dept = :userDept` および `d.min_role_level <= :userRoleLevel`）で事前絞り込みを行い、ベクトル類似度検索時の他部署・上位権限データ漏洩を遮断する。 | `RagChunkRepository.java` |
| **監査ログ完全性** | `RagQueryService.query` は `try/catch/finally` 構造により、正常応答・0 件応答だけでなく `embed` / 検索 / `chat` 例外発生時にも `[ERROR] <ExceptionClass>` として `audit_logs` へ記録する。 | `RagQueryService.java`, `AuditLogRepository.java` |
| **トランザクション境界** | `DocumentIngestionService.ingest` は外部 HTTP 埋め込み処理を DB トランザクション開始前に完了させ、文書・チャンクの DB 書き込みのみを `TransactionOperations.execute()` 内で原子的に実行する。 | `DocumentIngestionService.java` |
| **HITL 承認制御** | `ApprovalService` は `FOR UPDATE` 悲観ロックと `WHERE status = 'PENDING'` により二重承認を防止し、作成者と承認者の分離（`requesterId != reviewerId`）および `roleLevel >= 20` 権限検査を強制。業務実行と `audit_logs` 記録を同一トランザクション内で原子的に実行する。 | `ApprovalController.java`, `ApprovalService.java`, `ApprovalRepository.java`, `ApprovalActionExecutor.java` |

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
| **Day 2 / Phase 1 堅牢化 (`ADV-001`・`ADV-002`) & サニタイズ** | `RagChunkRepository` にチャンク単位 ACL フィルタがなく（`ADV-001`）、`RagQueryService` で `username`/`deptCode` の null/空検証が不足していた（`ADV-002`）。また `ci.yml`/`docker-compose.yml`/`application-dev.yml` のデフォルト文字列が `ExtraForbiddenPattern1` に抵触。 | `document_chunks` 側条件の未併用、`principal` 必須項目検証の欠如、および設定ファイル上の開発用デフォルト記載。 | チャンク単位 ACL 条件（`ADV-001`）と `principal` 検証（`ADV-002`）を追加し、設定ファイルの固定文字列を除去して `project_manifest.json` の厳格正規表現を維持。 | `RagQueryServiceTest`・`verify_sanitization.ps1` (`FINDINGS=0`) PASS |
| **Day 2 / Phase 3 (HITL)** | `ApprovalService` の `audit_logs` 記録がトランザクション外かつ例外握りつぶしとなっており、承認状態と監査ログの原子性が欠けていた（Qwen L1 `ADV-001`）。 | `recordAudit()` を `transactionOperations.execute()` の外で呼び出していた。 | `createDraft` および `transition` 内の同一トランザクションへ `recordAudit()` を統合し、失敗時はロールバックするよう修正。 | `ApprovalServiceTest`・`ApprovalControllerSecurityTest`・L2 クロス監査 `PASS` |

## 4. AI クロス監査・テスト実測メトリクス
| 回次 / 対象 | モデル / ツール | 所要時間 / コスト | 入出力トークン / 速度 | 判定 / 主な結果 |
|---|---|---|---|---|
| **Day 1 / Stage 1 事後監査** | `qwen4-unbound-128k:latest (IQ4_XS)` | `52.59s` | 入力 `5858` / 出力 `2870` (`78.8 tokens/s`) | `ADV-006`（P2）検出 → 修正済み |
| **Day 1 / Phase 2 事後監査 (Qwen)** | `qwen4-unbound-128k:latest (IQ4_XS)` | `52.47s` | 入力 `8699` / 出力 `2749` (`78.2 tokens/s`) | **`FAIL`**（`ADV-001` P1 検出） |
| **Day 1 / Phase 2 事後監査 (Claude)** | `claude-sonnet-5-5` | `33.3s` (`$0.0527`) | 構造化 JSON 監査 | **`FAIL`**（P1 5 件・P2 6 件検出） |
| **Day 1 / 修正後 全体最終監査 (Qwen)** | `qwen4-unbound-128k:latest (IQ4_XS)` | `53.44s` | 入力 `10975` / 出力 `2697` (`77.4 tokens/s`) | **`PASS`**（既知 P1 5 件すべて RESOLVED、Info 6 件 PASS） |
| **Day 2 / Phase 1・2 事前監査 (Qwen)** | `qwen4-unbound-128k:latest (IQ4_XS)` | `65.46s` | 入力 `4700` / 出力 `3979` (`80.8 tokens/s`) | `ADV-001`・`ADV-002`（P1）検出 → 修正済み |
| **Day 2 / Phase 3 HITL 事後監査 (Qwen)** | `qwen4-unbound-128k:latest (IQ4_XS)` | `28.29s` | 入力 `7365` / 出力 `2023` (`80.5 tokens/s`) | P0/P1 `0` 件、`ADV-001`（P2）検出 → 修正済み |
| **Day 2 / 最終クロス監査 (Qwen + Claude・修正後実行)** | `run_pipeline_core.ps1` (`-IncludeClaude -SkipCodex`) | `99s` (`$0.0569`) | 18 ファイル・L0\~L4 全ゲート実行 | **`PASS`**（修正後再実行にて L4 `OPEN = 0`・新規 P0/P1/P2 `0` 件） |
| **Day 2 / CI `pgvector` 実 DB 統合テスト (`8764218`)** | GitHub Actions (`pgvector/pgvector:pg16` + `./gradlew check --info`) | `58s` (Run `48696414895`) | `PostgresRepositoryIntegrationTest` 含む全テスト + 衛生ゲート | **`PASS`**（Exit Code `0`・`build-and-verify` 緑） |
| **Day 3 / Phase 4 事後検証 (`248d093`・L0 + L1 FullAudit)** | `run_pipeline_core.ps1` (`-LocalOnly -FullAudit`, `qwen4-unbound-128k:latest`) + Gradle | `21s` (L0) / `36s` (L1) | 73 ファイル・3 バッチ分割 L1 スキャン (`FILES=70 FINDINGS=0`) | **`PASS`**（`0 blocking P0/P1`, `0 P2/advisory`, `OPEN = 0`） |
| **Day 4 / Phase 5-1 事前設計監査 (Qwen + Claude + Codex)** | `qwen4-unbound-128k:latest` / `claude-sonnet-5-5` / `gpt-6.3-astra` | `69.36s` (Qwen) / `33s` (Claude) / `24s` (Codex) | Qwen 入力 `2316` / 出力 `4215` (`78 tokens/s`) | **設計指摘を実装へ反映済み**（POJO DI 分離・30 問 ACL 整合・注入ガード検証） |
| **Day 4 / Phase 5-1 事後検証 (L0 + L1 + L2\~L4)** | `run_pipeline_core.ps1` (`-IncludeClaude`, `qwen4-unbound-128k` + `claude-sonnet-5-5` + `gpt-6.3-astra`) + Gradle | `26s` (L0) / `32s` (L2\~L4) | 17 ファイル・3 モデル並列監査 + 是正後 L0 再検証 | **Codex 指摘 4 件を是正済み・L0 `BUILD SUCCESSFUL`** |

## 5. 検証済み範囲と未検証範囲（正直な分離記録）
- **検証済み（PASS）**:
  - `.\gradlew.bat compileJava test --tests "com.enterprise.assistant.eval.*" --tests "com.enterprise.assistant.rag.*" --tests "com.enterprise.assistant.approval.*" --tests "com.enterprise.assistant.ai.*" verifyZeroKorean verifySanitization verifyConfigConsistency --no-daemon` → `BUILD SUCCESSFUL`（`EvalDatasetLoaderTest`, `RagEvaluationRunnerTest`, `AiProfileConfigTest`, `DocumentIngestionServiceTest`, `RagQueryServiceTest`, `RagControllerSecurityTest`, `ApprovalServiceTest`, `ApprovalControllerSecurityTest`）
  - `tools\universal-audit-core\run_pipeline_core.ps1 -ManifestPath project_manifest.json -SkipBuild -LocalOnly -FullAudit` → **`PASS`**（`FILES=70 FINDINGS=0`, `QUEUE_STATUS=CLEAN OPEN=0`, 73 ファイル 3 バッチ `0 blocking P0/P1 findings, 0 P2/advisory`）
  - GitHub Actions `CI Quality Gate`（コミット `8764218` / Run `48696414895` / `58s`）→ `PostgresRepositoryIntegrationTest`（`RagChunkRepository.searchAuthorizedChunks`, `AuditLogRepository.insert`, `ApprovalRepository` `createDraft`/`findByIdForUpdate`/`transitionIfPending`）を含む実 `pgvector` 統合テストおよび `./gradlew check --info` 全ゲート PASS
- **未検証（ローカル環境制約・Phase 6 対象）**:
  - ローカル実機環境での `AiAssistantApplicationTests.contextLoads()` および実機 PostgreSQL（`pgvector`）・Ollama（`bge-m3`）結合 E2E テスト（現環境に `docker` CLI が未導入・ローカル PostgreSQL 未起動のため、Phase 6 Day 6 で検証予定）。

## 6. 次フェーズ以降の追加証跡計画（Day 5 \~ Day 10）
- **Day 5（定量評価メトリクス）**: 30 問自動評価の権限外文書遮断率（%）、根拠出典一致率（%）、平均応答時間（ms）を実測表として追記する。
- **Day 6\~7（実機 E2E・同時実行・注入防御実測）**: `pgvector` + `bge-m3` + `qwen4-unbound-128k` 実機質疑応答ログ、同時承認競合（2 件同時 approve → `200` / `409`）再現結果、プロンプトインジェクション防御テスト結果を追記する。
- **Day 9\~10（可視化・API 入出力例・表記統一）**: `要求 → RBAC → pgvector → HITL` 構成フロー図および API リクエスト/レスポンス JSON 例を追記し、§4・`GEMINI.md` 内の Claude 実モデル名表記を `qa-profile.json` の実タグに合わせて最終確定する。
