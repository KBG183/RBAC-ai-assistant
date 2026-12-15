# プロジェクト4 品質・セキュリティ証跡書（Living Document）

- **詳細証跡書（全件ログ）**: [EVIDENCE_REPORT_DETAILED.md](EVIDENCE_REPORT_DETAILED.md)（コミット履歴・`finding_queue.json` 21 件台帳・`audit/evidence/*` 24 件ローカル専用アーカイブ（非公開）・CI URL）

## 1. プロジェクト概要と進捗状況
- **対象システム**: 社内権限ベース AI 業務アシスタント（Spring Boot 4.2.0 / Java 17 / PostgreSQL `pgvector` / Ollama `qwen4-unbound-128k` + `bge-m3` / `universal-audit-core`）
- **4 本柱**:
  1. 権限ベース RAG（SQL `WHERE` 句での事前フィルタリング + 文書/ページ/チャンク出典付与）
  2. 承認型実行 HITL（`approval_requests` の `PENDING` 起案と承認トランザクション）
  3. 全件監査ログ（`audit_logs`）および OpenAI 互換プロバイダー抽象化
  4. 30 問自動評価セット（遮断率・出典精度）および汎用エンジン還元
- **進捗状況（Part 6 / Phase 6-1 時点）**:
  - **完了**: Phase 0（インフラ・Flyway DDL `V1__init.sql`・`universal-audit-core` 導入）、Phase 1（AI クライアント・文書登録・RAG 検索・堅牢化補完）、Phase 2（サーバー側 `AssistantUserPrincipal` 認証バインディング・`audit_logs` 全件記録）、Phase 3（HITL 承認ワークフロー：`approval_requests` 状態機械・起案者/承認者分離・悲観ロック・原子監査記録、CI 向け `pgvector` 実 DB 統合テスト追加）、Phase 4（Part 3: プロファイル切替 `ollama`/`openai`、`PromptInjectionGuard`、出典ページ・引用メタデータ整備）、Phase 5-1（Part 4: 30 問構造化評価データセット `rag_eval_dataset_30.json`・`EvalDatasetLoader`・`RagEvaluationRunner` 実装および単体テスト構築）、Phase 5-2（Part 5: `RagEvaluationCli`・`EvalReportFormatter`・Gradle `runRagEval` タスク・`CITE-02/04/06/08/10` 混在チャンク強化・`ai-rag-rbac` ルールパック還元・汎用エンジン L4/予算/キュー言語保護堅牢化）、Phase 6-1（Part 6: 実機 `pgvector` + `bge-m3` + `qwen4-unbound-128k` E2E 検証、文書 SSOT・`RUN_LIVE_E2E` 整合化、共用エンジン相対パス `Waive`・L2 重大度整合・文字種 CI ゲート是正）
  - **残課題**: Phase 6-2\~5（Part 7\~10: 同時承認競合再現・プロンプトインジェクション実測・全数クロス監査・最終証跡確定）

## 2. コアセキュリティ・アーキテクチャ統制
| 統制領域 | 実装内容 | 対象ファイル |
|---|---|---|
| **認証・RBAC バインディング** | `SecurityConfig` にて `anyRequest().authenticated()`（Stateless + HTTP Basic）を強制し、`RagQueryRequest` からクライアント指定の部署・役職フィールドを排除。`RagController` は `@AuthenticationPrincipal AssistantUserPrincipal` からサーバー検証済み `deptCode`・`roleLevel` を取得する。 | `SecurityConfig.java`, `AssistantUserPrincipal.java`, `UserAccountRepository.java`, `DatabaseUserDetailsService.java`, `RagController.java`, `RagQueryRequest.java` |
| **SQL 事前フィルタリング** | `RagChunkRepository.searchAuthorizedChunks` は `documents` テーブル（`d.allowed_dept = 'ALL' OR d.allowed_dept = :userDept` および `d.min_role_level <= :userRoleLevel`）で事前絞り込みを行い、ベクトル類似度検索時の他部署・上位権限データ漏洩を遮断する。 | `RagChunkRepository.java` |
| **監査ログ完全性** | `RagQueryService.query` は `try/catch/finally` 構造により、正常応答・0 件応答だけでなく `embed` / 検索 / `chat` 例外発生時にも `[ERROR] <ExceptionClass>` として `audit_logs` へ記録する。 | `RagQueryService.java`, `AuditLogRepository.java` |
| **トランザクション境界** | `DocumentIngestionService.ingest` は外部 HTTP 埋め込み処理を DB トランザクション開始前に完了させ、文書・チャンクの DB 書き込みのみを `TransactionOperations.execute()` 内で原子的に実行する。 | `DocumentIngestionService.java` |
| **HITL 承認制御** | `ApprovalService` は `FOR UPDATE` 悲観ロックと `WHERE status = 'PENDING'` により二重承認を防止し、作成者と承認者の分離（`requesterId != reviewerId`）および `roleLevel >= 20` 権限検査を強制。業務実行と `audit_logs` 記録を同一トランザクション内で原子的に実行する。 | `ApprovalController.java`, `ApprovalService.java`, `ApprovalRepository.java`, `ApprovalActionExecutor.java` |
| **自動評価 CLI・レポート制御** | `RagEvaluationCli` は `--mode` の Fail-Closed 検証、`resolveConfinedDatasetPath`/`resolveConfinedOutputPath` による許可ルート閉じ込め（リンク検査含む）、入出力衝突防止を実施。`EvalReportFormatter` は `mode="in-memory-rbac"` と実 DB/実 API 未検証フラグを出力へ明記する。 | `RagEvaluationCli.java`, `EvalReportFormatter.java`, `build.gradle` |

## 3. トラブルシューティング・改善履歴（問題点 → 原因 → 改善点 → 解決法）
| 日次/段階 | 問題点 | 原因 | 改善点・解決法 | 検証結果 |
|---|---|---|---|---|
| **Part 1 / Stage 1 (`ADV-006`)** | `DocumentIngestionService.ingest` が `@Transactional` 内で外部埋め込み HTTP I/O を実行し、DB コネクションを長時間占有するリスクがあった。 | 埋め込みベクトル生成ループと DB INSERT を同一 `@Transactional` メソッドに混在させていた。 | `embeddings.embed()` をトランザクション外へ移動し、`TransactionOperations.execute()` で DB 保存のみを囲む構成に分離。 | `DocumentIngestionServiceTest.computesEmbeddingsBeforeOpeningDatabaseTransaction`（`InOrder` 検証）PASS |
| **Part 1 / Phase 2 (`call_ai.ps1`)** | `call_codex.ps1 -Mode Implement` 実行時に `codex.exe` が使用量上限に達し、33,526 トークン消費後に Phase 2 ファイルがディスクに保存されなかった。 | `call_ai.ps1` が `-Mode Implement` 時に `--approve-for-me` のみを渡し `--sandbox` を明示しなかったため、`sandbox: read-only` + サーバー側自動承認（`Automatic approval review`）経由で実行されていた。 | `tools/universal-audit-core/call_ai.ps1` の `-Mode Implement` 分岐を `--sandbox workspace-write` に修正し、`check_engine_sync.ps1 -WriteManifest` で SHA-256 マニフェストを再同期。 | PowerShell 構文 `PARSE_OK`、`check_engine_sync.ps1 -ManifestOnly` `STATE=SYNCED STALE=0` |
| **Part 1 / Phase 2 (P1-1 / `ADV-001`)** | `RagQueryService.query` で `chatClient.chat()` や検索が例外を投げた場合、`auditLogs.insert()` が実行されず失敗クエリが監査ログから欠落していた。 | 成功経路の 2 箇所のみで `auditLogs.insert()` を呼び出していた。 | `try/catch/finally` を導入し、例外時も `[ERROR] <ExceptionClass>` と取得済みチャンク ID を `finally` で永続化。 | `RagQueryServiceTest.recordsAuditLogEvenWhenChatClientFails` PASS |
| **Part 1 / Phase 2 (P1-2)** | `DocumentIngestionService` に `TransactionOperations.withoutTransaction()` への null フォールバックと 2 引数コンストラクタが残り、非トランザクション実行の余地があった。 | テスト容易性のためにフォールバックを残していた。 | null フォールバックと 2 引数コンストラクタを削除し、`Objects.requireNonNull(transactionOperations)` で必須注入に変更。 | `DocumentIngestionServiceTest` PASS |
| **Part 1 / Phase 2 (P1-3)** | `AssistantUserPrincipal`（Java `record`）の自動生成 `toString()` が `passwordHash` を含み、ログ出力時にハッシュ露出リスクがあった。 | `record` のデフォルト `toString()` を上書きしていなかった。 | `toString()` をオーバーライドし `passwordHash=[PROTECTED]` にマスク化。 | コンパイル・`RagControllerSecurityTest` PASS |
| **Part 1 / Phase 2 (P1-4)** | `RagChunkRepository` が `document_chunks` 側の複製 ACL カラムでフィルタしており、親文書 `documents` の権限変更時に不整合が起きる恐れがあった。 | 検索クエリの `WHERE` 条件が `dc.allowed_dept` / `dc.min_role_level` を参照していた。 | `JOIN documents d` の `d.allowed_dept`・`d.min_role_level` 基準へ変更。 | `RagQueryServiceTest` PASS・最終 Qwen 監査 `PASS` |
| **Part 1 / Phase 2 (P1-5 & P2)** | `application.yml` に開発用 DB パスワード/API キーのデフォルト値が存在し、`RagQueryRequest.query` に上限長がなく、`DatabaseUserDetailsService` が例外に `username` を含めていた。 | ベース設定と `dev` プロファイルが未分離で、入力長・例外文言の防御が不足していた。 | `application-dev.yml` へ開発デフォルトを隔離し、`@Size(max = 2000)` を追加、例外文言を `"Invalid credentials."` に統一。 | `compileJava`・`verify_sanitization.ps1` (`FINDINGS=0`) PASS |
| **Part 2 / Phase 1 堅牢化 (`ADV-001`・`ADV-002`) & サニタイズ** | `RagChunkRepository` にチャンク単位 ACL フィルタがなく（`ADV-001`）、`RagQueryService` で `username`/`deptCode` の null/空検証が不足していた（`ADV-002`）。また `ci.yml`/`docker-compose.yml`/`application-dev.yml` のデフォルト文字列が `ExtraForbiddenPattern1` に抵触。 | `document_chunks` 側条件の未併用、`principal` 必須項目検証の欠如、および設定ファイル上の開発用デフォルト記載。 | チャンク単位 ACL 条件（`ADV-001`）と `principal` 検証（`ADV-002`）を追加し、設定ファイルの固定文字列を除去して `project_manifest.json` の厳格正規表現を維持。 | `RagQueryServiceTest`・`verify_sanitization.ps1` (`FINDINGS=0`) PASS |
| **Part 2 / Phase 3 (HITL)** | `ApprovalService` の `audit_logs` 記録がトランザクション外かつ例外握りつぶしとなっており、承認状態と監査ログの原子性が欠けていた（Qwen L1 `ADV-001`）。 | `recordAudit()` を `transactionOperations.execute()` の外で呼び出していた。 | `createDraft` および `transition` 内の同一トランザクションへ `recordAudit()` を統合し、失敗時はロールバックするよう修正。 | `ApprovalServiceTest`・`ApprovalControllerSecurityTest`・L2 クロス監査 `PASS` |
| **Part 5 / 前提是正 (`ceed17e`, `d36954f`)** | OpenAI 埋め込み呼出の次元不一致リスク（`1024` vs `1536`）、`verifyZeroKorean` の `src/**/*.json`・`.agents/**` 未対象、および `call_ai.ps1` の AppxPackage 探索順・バージョン比較・プリセット不一致。 | `dimensions` パラメータ未送信、CI/Gradle 検査対象の抜け、文字列ソートおよび旧モデル名残存。 | `OpenAiEmbeddingClient` に `dimensions` 送信を追加、Gradle/CI 検査範囲を拡張、`[version]` ソートと `gpt-6.3-astra` プリセット統一を適用。 | `CI Quality Gate` (`49220550153`)・`Engine CI` (`49219993891`) PASS |
| **Part 5 / Phase 5-2・汎用エンジン還元** | `run_pipeline_core.ps1` で L2 幻影フィルタ後の P2 のみ `FAIL` が L4 で誤遮断される事象、セッション予算の単体呼出制限、およびキュー更新時の非対象文字混入リスク。 | `findings.Count -eq 0` の `FAIL` 判定処理、単体呼出デフォルト上限、キュー文字列エスケープ未適用。 | 生 `findings` 0 件の `FAIL` のみ遮断するよう是正、`$runId` 単位の予算管理（単体 `-1`）、`manage_finding_queue.ps1` `-SanitizeKorean`（`\uXXXX` 化）を実装。 | Pester `72/72 PASS`・`check_engine_sync.ps1` `STATE=SYNCED` |
| **Part 6 補完 / 外部検収指摘是正・共用エンジン L2/パス堅牢化** | `manage_finding_queue.ps1` の `Get-TargetFileSha256` が相対パス `Waive` で `Join-Path ''` 例外終了、`pipeline_helpers.ps1` のセキュリティパターン不足、`run_pipeline_core.ps1` L2 の無条件遮断、および `RBAC-ai-assistant` 文書・`RUN_LIVE_E2E`・非公開表記不整合。 | 相対パス正規化・境界検査の欠如、パターン網羅不足、L2 重大度非分割、および Phase 6-1 完了後の文書・環境変数名同期漏れ。 | `GetUnresolvedProviderPathFromPSPath` + リポジトリ境界検査を実装、`Test-L2ProviderVerdictBlocking` 抽出（`HOLD`/空・全拒否 `FAIL` は Fail-Closed 維持）、区切り文字認識型パターン拡張、スクリプト文言の英語統一、`engine-ci.yml` 文字種ゲート追加、文書 SSOT 同期および `build.gradle` 旧環境変数表記遮断ゲート追加。 | Pester `104/104 PASS`、`check_engine_sync.ps1` `37/37 SYNCED`、`verify_sanitization.ps1` `FINDINGS=0`、`.\gradlew.bat check` `BUILD SUCCESSFUL`（`runRagEval` `30/30`） |
| **Part 6 補完 / ハーネス・規約文書整合性是正** | `.agents/hooks/pre_cmd_guard.ps1:35-42` のラッパーパス誤記、`GEMINI.md`・`AGENTS.md` 間の L2 `-IncludeClaude` / L4 成果物 / 優先順位不整合、およびプロジェクト固有上書き未明記。 | フック案内パスと実パス（`tools/universal-audit-core/`）の乖離および規約文書間の単一情報源同期不足。 | `pre_cmd_guard.ps1` パス修正、`GEMINI.md` §1・§2 / `AGENTS.md` §0.4・§1・§2 統一、および Qwen 整合性監査指摘（`ADV-001`～`ADV-003`）反映。 | `.\gradlew.bat check` `BUILD SUCCESSFUL`（`runRagEval` `30/30`）、Qwen 整合性監査完了 |

## 4. AI クロス監査・テスト実測メトリクス
| 回次 / 対象 | モデル / ツール | 所要時間 / コスト | 入出力トークン / 速度 | 判定 / 主な結果 |
|---|---|---|---|---|
| **Part 1 / Stage 1 事後監査** | `qwen4-unbound-128k:latest (IQ4_XS)` | `52.59s` | 入力 `5858` / 出力 `2870` (`78.8 tokens/s`) | `ADV-006`（P2）検出 → 修正済み |
| **Part 1 / Phase 2 事後監査 (Qwen)** | `qwen4-unbound-128k:latest (IQ4_XS)` | `52.47s` | 入力 `8699` / 出力 `2749` (`78.2 tokens/s`) | **`FAIL`**（`ADV-001` P1 検出） |
| **Part 1 / Phase 2 事後監査 (Claude)** | `claude-sonnet-5-5` | `33.3s` (`$0.0527`) | 構造化 JSON 監査 | **`FAIL`**（P1 5 件・P2 6 件検出） |
| **Part 1 / 修正後 全体最終監査 (Qwen)** | `qwen4-unbound-128k:latest (IQ4_XS)` | `53.44s` | 入力 `10975` / 出力 `2697` (`77.4 tokens/s`) | **`PASS`**（既知 P1 5 件すべて RESOLVED、Info 6 件 PASS） |
| **Part 2 / Phase 1・2 事前監査 (Qwen)** | `qwen4-unbound-128k:latest (IQ4_XS)` | `65.46s` | 入力 `4700` / 出力 `3979` (`80.8 tokens/s`) | `ADV-001`・`ADV-002`（P1）検出 → 修正済み |
| **Part 2 / Phase 3 HITL 事後監査 (Qwen)** | `qwen4-unbound-128k:latest (IQ4_XS)` | `28.29s` | 入力 `7365` / 出力 `2023` (`80.5 tokens/s`) | P0/P1 `0` 件、`ADV-001`（P2）検出 → 修正済み |
| **Part 2 / 最終クロス監査 (Qwen + Claude・修正後実行)** | `run_pipeline_core.ps1` (`-IncludeClaude -SkipCodex`) | `99s` (`$0.0569`) | 18 ファイル・L0\~L4 全ゲート実行 | **`PASS`**（修正後再実行にて L4 `OPEN = 0`・新規 P0/P1/P2 `0` 件） |
| **Part 2 / CI `pgvector` 実 DB 統合テスト (`8764218`)** | GitHub Actions (`pgvector/pgvector:pg16` + `./gradlew check --info`) | `58s` (Run `48696414895`) | `PostgresRepositoryIntegrationTest` 含む全テスト + 衛生ゲート | **`PASS`**（Exit Code `0`・`build-and-verify` 緑） |
| **Part 3 / Phase 4 事後検証 (`248d093`・L0 + L1 FullAudit)** | `run_pipeline_core.ps1` (`-LocalOnly -FullAudit`, `qwen4-unbound-128k:latest`) + Gradle | `21s` (L0) / `36s` (L1) | 73 ファイル・3 バッチ分割 L1 スキャン (`FILES=70 FINDINGS=0`) | **`PASS`**（`0 blocking P0/P1`, `0 P2/advisory`, `OPEN = 0`） |
| **Part 4 / Phase 5-1 事前設計監査 (Qwen + Claude + Codex)** | `qwen4-unbound-128k:latest` / `claude-sonnet-5-5` / `gpt-6.3-astra` | `69.36s` (Qwen) / `33s` (Claude) / `24s` (Codex) | Qwen 入力 `2316` / 出力 `4215` (`78 tokens/s`) | **設計指摘を実装へ反映済み**（POJO DI 分離・30 問 ACL 整合・注入ガード検証） |
| **Part 4 / Phase 5-1 事後検証 (L0 + L1 + L2\~L4)** | `run_pipeline_core.ps1` (`-IncludeClaude`, `qwen4-unbound-128k` + `claude-sonnet-5-5` + `gpt-6.3-astra`) + Gradle | `26s` (L0) / `32s` (L2\~L4) | 17 ファイル・3 モデル並列監査 + 是正後 L0 再検証 | **Codex 指摘 4 件を是正済み・L0 `BUILD SUCCESSFUL`** |
| **Part 5 / Phase 5-2 事前設計監査 (Qwen + Claude + Codex)** | `qwen4-unbound-128k:latest` / `claude-sonnet-5-5` / `gpt-6.3-astra` | 並列実行 | CLI・フォーマッタ・混在チャンク・ルールパック設計監査 | **P0/P1/P2 指摘を実装へ反映済み**（パス閉じ込め・`--mode` Fail-Closed 等） |
| **Part 5 / 30 問インメモリ評価 (`runRagEval`)** | `./gradlew runRagEval` (`mode="in-memory-rbac"`) | `24s` (Gradle 全体) / `avgLatency=2.87ms` | 30 問（部署 10 / 役職 10 / 出典 10・`CITE-02/04/06/08/10` 混在チャンク） | **`30/30 PASS`**（遮断率 `100.00%`・出典精度 `100.00%`・監査ログ `30` 件、実 DB 未接続） |
| **Part 5 / 汎用エンジン還元 事前監査 (Qwen + Codex)** | `qwen4-unbound-128k:latest` / `gpt-6.3-astra` | `109.7s` (Qwen) / `126.1s` (Codex) | エンジン堅牢化 3 候補並列監査 | **最適設計を実装へ反映済み**（L4 誤検知緩和・`$runId` 予算・`-SanitizeKorean`） |
| **Part 5 / 汎用エンジン検証 (Pester + Sync)** | `Invoke-Pester` + `check_engine_sync.ps1 -ManifestOnly` | 72 テスト | `engine.Core.Tests.ps1` (23) + `engine.Features.Tests.ps1` (49) | **`72/72 PASS`**・`STATE=SYNCED STALE=0 FILES=37` |
| **Part 5 / Phase 5-2 事後 L1\~L4 クロス監査 (`task-695`)** | `run_pipeline_core.ps1` (`-IncludeClaude -SkipBuild -Phase "PostDiff"`) | `2m51s` | Qwen + Claude + Codex + L3 実証反証 | **`PASS`**（L3 誤検知 3 件却下・P2/Advisory 2 件記録・blocking P0/P1 `0` 件・`OPEN = 0`） |
| **Part 5 / Medium 是正監査 (`8a34d59`, `c943a85`)** | `qwen4-unbound-128k:latest` / `gpt-6.3-astra` + Gradle + Pester + CI | `115.57s` (Qwen) / `66.3s` (Codex) | Qwen `3456/7475` (`73.9 tok/s`), `runRagEval` `30/30` (`3.77ms`), Pester `101/101`, CI `#49233205993` & `#49233193100` | **`PASS`**（入力検証 400 監査ログ補完・L2/L1/予算/JSON エスケープ是正・両 CI 緑） |
| **Part 6 / Phase 6-1 事前設計監査 (Qwen + Codex)** | `qwen4-unbound-128k:latest` / `gpt-6.3-astra` | `51.67s` (Qwen) / `23.0s` (Codex, `$0.0179`) | Qwen 入力 `1984` / 出力 `2859` (`77.1 tokens/s`) | **設計指摘を実装へ反映済み**（`embeddingBaseUrl`/`embeddingApiKey` 分離・同一部署 `roleLevel=29 vs 30` 境界・別トランザクション監査ログ検証） |
| **Part 6 / 実機 `pgvector` + `bge-m3` + `qwen4-unbound-128k` E2E (`liveE2eTest`)** | Docker `pgvector/pgvector:pg16` + Ollama (`bge-m3` 1024d / `qwen4-unbound-128k`) | `.\gradlew.bat liveE2eTest` & `.\gradlew.bat check` | 匿名 401・HTTP Basic 認証・RBAC 5 ケース・400 検証/注入例外・`audit_logs` コミット検証 | **`PASS`**（実機 DB・実モデル・Security/Controller 全区間 E2E および固有レポート記録 PASS） |
| **Part 6 補完 / 修正・改善案 事前設計監査 (Qwen + Codex)** | `qwen4-unbound-128k:latest (IQ4_XS)` / `gpt-6.3-astra` | `55.95s` (Qwen) / `$0.044664` (Codex) | Qwen 入力 `2772` / 出力 `3276` (`78.1 tokens/s`) | **`FAIL`**（L2 空・全拒否 `FAIL` の fail-open 懸念、CWD/ルート仮定、`HOLD` 降格リスク、`token` 部分一致衝突を検出 → 実装前に全件反映） |
| **Part 6 補完 / 事後 Qwen 監査・Pester・Gradle 決定論的ゲート** | `qwen4-unbound-128k:latest (IQ4_XS)` / Pester / Gradle | `37.79s` (Qwen) / `9s` (Gradle) | Qwen 入力 `5275` / 出力 `2732` (`77.3 tokens/s`) | **`PASS`**（`Get-TargetFileSha256` 欠陥 0 件・Pester `104/104 PASS`・`check_engine_sync.ps1` `37/37 SYNCED`・`.\gradlew.bat check` `runRagEval` `30/30` 全 PASS） |
| **Part 6 補完 / 規約整合性監査 & P6-6 証跡初稿生成** | `qwen4-unbound-128k:latest (IQ4_XS)` / Gradle | `54.1s` + `29.99s` (Qwen) / `10s` (Gradle) | 監査 `5009` / `2932` (`77.1 tokens/s`)、初稿 `1263` / `2114` (`72 tokens/s`) | **`PASS`**（`ADV-001`～`ADV-003` 是正・`.\gradlew.bat check` `runRagEval` `30/30` 全 PASS） |

## 5. 検証済み範囲と未検証範囲（正直な分離記録）
- **検証済み（PASS）**:
  - `.\gradlew.bat check --rerun-tasks`（`CI=true`, ローカル Docker `pgvector/pgvector:pg16` 稼働）→ `BUILD SUCCESSFUL in 29s`（`AiAssistantApplicationTests.contextLoads`, `PostgresRepositoryIntegrationTest`, `AiProfileConfigTest`, `runRagEval` `30/30`, `verifyConfigConsistency`, `verifySanitization`, `verifyZeroKorean`）
  - `LivePgvectorOllamaE2ETest`（`RUN_LIVE_E2E=true`, 実機 `pgvector` + `bge-m3` 1024d + `qwen4-unbound-128k`）→ `BUILD SUCCESSFUL in 44s`（5 ケース実機質疑応答・RBAC 遮断・`audit_logs` 永続化検証 PASS）
  - `tools\universal-audit-core\run_pipeline_core.ps1 -ManifestPath "project_manifest.json" -IncludeClaude -SkipBuild -Phase "PostDiff"` → **`VERIFICATION RESULT: PASS (All Gates Green)`**（`2m51s`, `OPEN = 0`, `TOTAL = 21`）
  - 汎用エンジン Pester テスト（`engine.Core.Tests.ps1` 23 件 + `engine.Features.Tests.ps1` 49 件 = **`72/72 PASS`**）および `check_engine_sync.ps1 -ManifestOnly`（`STATE=SYNCED STALE=0 MODE=B FILES=37`）
  - GitHub Actions `CI Quality Gate`（コミット `ceed17e` / Run `49220550153` / `1m14s`）および `Engine CI`（コミット `d36954f` / Run `49219993891`）→ `PostgresRepositoryIntegrationTest` を含む全ゲート PASS
- **未検証（Phase 6-2 以降対象）**:
  - 同時承認競合（2 件同時 approve → `200` / `409`）再現テストおよび Phase 6-2 境界補強（Part 7 で実施予定）。`runRagEval` 自体は `mode="in-memory-rbac"` の 30 問ベンチマーク。

## 6. 次フェーズ以降の追加証跡計画（Part 7 \~ Part 10）
- **Part 7（シードユーザー・実機 E2E・同時実行・注入防御実測）**: シードユーザー（`V2__seed.sql` または `dev` プロファイル）導入、`pgvector` + `bge-m3` + `qwen4-unbound-128k` 実機質疑応答ログ、同時承認競合（2 件同時 approve → `200` / `409`）再現結果、プロンプトインジェクション防御テスト結果を追記する。
- **Part 9\~10（可視化・API 入出力例・表記統一）**: `要求 → RBAC → pgvector → HITL` 構成フロー図および API リクエスト/レスポンス JSON 例を追記し、§4・`GEMINI.md` 内の Claude 実モデル名表記を `qa-profile.json` の実タグに合わせて最終確定する。
