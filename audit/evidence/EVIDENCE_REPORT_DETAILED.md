# プロジェクト4 詳細品質・セキュリティ証跡書（Day 1 ~ Day 5 全件詳細ログ）

## 1. 本詳細証跡書の構成と要約版との役割分担

本証跡書は、プロジェクト4（社内権限ベース AI 業務アシスタント）の Day 1（2026-12-10）から Day 5（2026-12-14）にかけて発生した全品質・セキュリティ監査事象、欠陥検出、原因分析、是正措置、および検証証明を時系列で網羅的に記録する詳細版ドキュメントである。

要約版（高レベルな進捗概要・アーキテクチャ統制・主要メトリクス一覧）は [EVIDENCE_REPORT.md](EVIDENCE_REPORT.md) を参照されたい。本詳細証跡書は、各事象の完全な再現性・追跡可能性・監査証跡としての役割を担い、要約版で参照される根拠資料として機能する。

**構成:**
- §2: 日次別エラー・欠陥・原因・是正・検証詳細タイムライン（Day 1 ~ Day 5）
- §3: `audit/runs/` 日次・モデル別 AI 監査実行集計（全 146 ランディレクトリ）
- §4: Finding Queue 全件追跡台帳（`audit/finding_queue.json` 全 21 件）
- §5: パイプラインゲート実行アーカイブ（`audit/evidence/*` 全 24 件）
- §6: 未検証スコープおよび残存制約

---

## 2. 日次別（Day 1 ~ Day 5）エラー・欠陥・原因・是正・検証詳細タイムライン

### Day 1（2026-12-10）: 基盤・認証RBAC・監査基盤（ADV-006, call_ai.ps1 sandbox, P1-1~P1-5, P2）

#### 事象 1-1: ADV-006 — DocumentIngestionService トランザクション境界違反

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-10 / Stage 1 事後監査 / `qwen4-unbound-128k:latest (IQ4_XS)` |
| **エラー/所見** | `DocumentIngestionService.ingest` が `@Transactional` 内で外部埋め込み HTTP I/O を実行し、DB コネクションを長時間占有するリスクを検出。Finding ID: `ADV-006`（重大度 P2） |
| **根本原因** | 埋め込みベクトル生成ループ（外部 HTTP 呼出）と DB INSERT を同一 `@Transactional` メソッドに混在させていた。埋め込み生成が完了するまで DB コネクションが保持され、高負荷時にコネクションプール枯渇が発生し得た。 |
| **是正措置** | `embeddings.embed()` をトランザクション外へ移動し、`TransactionOperations.execute()` で DB 保存（文書・チャンク書き込み）のみを原子的に囲む構成に分離。外部 I/O と DB 書き込みの境界を明確に分離。 |
| **検証証明** | `DocumentIngestionServiceTest.computesEmbeddingsBeforeOpeningDatabaseTransaction`（`InOrder` 検証）PASS。事後 Qwen 監査: 所要時間 `52.59s`、入力 `5858` トークン / 出力 `2870` トークン（`78.8 tokens/s`）、判定 `ADV-006`（P2）→ 修正済み確認。 |

#### 事象 1-2: call_ai.ps1 sandbox 設定不備

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-10 / Phase 2 / `call_codex.ps1 -Mode Implement` 実行時 |
| **エラー/所見** | `codex.exe` が使用量上限に達し、33,526 トークン消費後に Phase 2 ファイルがディスクに保存されなかった。 |
| **根本原因** | `call_ai.ps1` が `-Mode Implement` 時に `--approve-for-me` のみを渡し `--sandbox` を明示しなかったため、`sandbox: read-only` + サーバー側自動承認（`Automatic approval review`）経由で実行されていた。書き込み権限がないためファイル出力が失敗。 |
| **是正措置** | `tools/universal-audit-core/call_ai.ps1` の `-Mode Implement` 分岐を `--sandbox workspace-write` に修正。`check_engine_sync.ps1 -WriteManifest` で SHA-256 マニフェストを再同期。 |
| **検証証明** | PowerShell 構文検査 `PARSE_OK`、`check_engine_sync.ps1 -ManifestOnly` → `STATE=SYNCED STALE=0`。 |

#### 事象 1-3: P1-1 / ADV-001 — RagQueryService 監査ログ欠落

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-10 / Phase 2 / Claude 事後監査（`claude-sonnet-5-5`、所要時間 `33.3s`、コスト `$0.0527`）および Qwen 事後監査（`qwen4-unbound-128k:latest`、所要時間 `52.47s`、入力 `8699` / 出力 `2749`、`78.2 tokens/s`） |
| **エラー/所見** | `RagQueryService.query` で `chatClient.chat()` や検索が例外を投げた場合、`auditLogs.insert()` が実行されず失敗クエリが監査ログから欠落。両監査モデルとも `FAIL` 判定（Claude: P1 5 件・P2 6 件検出、Qwen: `ADV-001` P1 検出）。 |
| **根本原因** | 成功経路の 2 箇所のみで `auditLogs.insert()` を呼び出しており、例外発生時のフォールバック記録が存在しなかった。 |
| **是正措置** | `try/catch/finally` 構造を導入。例外時も `[ERROR] <ExceptionClass>` と取得済みチャンク ID を `finally` ブロックで永続化。正常・0 件・例外の全経路で監査ログが保証される設計に変更。 |
| **検証証明** | `RagQueryServiceTest.recordsAuditLogEvenWhenChatClientFails` PASS。修正後全体最終監査（Qwen、所要時間 `53.44s`、入力 `10975` / 出力 `2697`、`77.4 tokens/s`）→ **`PASS`**（既知 P1 5 件すべて RESOLVED、Info 6 件 PASS）。 |

#### 事象 1-4: P1-2 — DocumentIngestionService null フォールバック残存

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-10 / Phase 2 / Claude 事後監査 |
| **エラー/所見** | `DocumentIngestionService` に `TransactionOperations.withoutTransaction()` への null フォールバックと 2 引数コンストラクタが残り、非トランザクション実行の余地があった。 |
| **根本原因** | テスト容易性のためにフォールバックを残していた。本番環境で `TransactionOperations` が null となるケースでトランザクション保護なしの DB 書き込みが発生し得た。 |
| **是正措置** | null フォールバックと 2 引数コンストラクタを削除し、`Objects.requireNonNull(transactionOperations)` による必須注入に変更。 |
| **検証証明** | `DocumentIngestionServiceTest` PASS。 |

#### 事象 1-5: P1-3 — AssistantUserPrincipal toString() passwordHash 露出

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-10 / Phase 2 / Claude 事後監査 |
| **エラー/所見** | `AssistantUserPrincipal`（Java `record`）の自動生成 `toString()` が `passwordHash` を含み、ログ出力時にハッシュ露出リスクがあった。 |
| **根本原因** | `record` のデフォルト `toString()` を上書きしておらず、全フィールドが平文で出力されていた。 |
| **是正措置** | `toString()` をオーバーライドし `passwordHash=[PROTECTED]` にマスク化。 |
| **検証証明** | コンパイル成功・`RagControllerSecurityTest` PASS。 |

#### 事象 1-6: P1-4 — RagChunkRepository ACL 参照先不整合

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-10 / Phase 2 / Claude 事後監査 |
| **エラー/所見** | `RagChunkRepository` が `document_chunks` 側の複製 ACL カラム（`dc.allowed_dept` / `dc.min_role_level`）でフィルタしており、親文書 `documents` の権限変更時に不整合が起きる恐れがあった。 |
| **根本原因** | 検索クエリの `WHERE` 条件がチャンクテーブルの複製カラムを参照しており、親文書の権限更新時にチャンク側が同期されない設計欠陥。 |
| **是正措置** | `JOIN documents d` の `d.allowed_dept`・`d.min_role_level` 基準へ変更。権限の正（ソース・オブ・トゥルース）を親文書テーブルに一本化。 |
| **検証証明** | `RagQueryServiceTest` PASS・最終 Qwen 監査 `PASS`。 |

#### 事象 1-7: P1-5 & P2 — 設定デフォルト・入力長・例外文言

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-10 / Phase 2 / Claude 事後監査 |
| **エラー/所見** | (1) `application.yml` に開発用 DB パスワード/API キーのデフォルト値が存在。(2) `RagQueryRequest.query` に上限長がなく、巨大ペイロードによる DoS リスク。(3) `DatabaseUserDetailsService` が例外に `username` を含めていた（情報漏洩）。 |
| **根本原因** | ベース設定と `dev` プロファイルが未分離で、入力長・例外文言の防御が不足していた。 |
| **是正措置** | `application-dev.yml` へ開発デフォルトを隔離。`@Size(max = 2000)` を追加。例外文言を `"Invalid credentials."` に統一（ユーザー名を漏らさない）。 |
| **検証証明** | `compileJava` PASS・`verify_sanitization.ps1` → `FINDINGS=0` PASS。 |

---

### Day 2（2026-12-11）: Phase 1 堅牢化 & Phase 3 HITL 承認ワークフロー（ADV-001/002, サニタイズ, HITL 原子性, CI pgvector）

#### 事象 2-1: ADV-001 — RagChunkRepository チャンク単位 ACL フィルタ欠落

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-11 / Phase 1 事前監査 / `qwen4-unbound-128k:latest (IQ4_XS)`（所要時間 `65.46s`、入力 `4700` / 出力 `3979`、`80.8 tokens/s`） |
| **エラー/所見** | `RagChunkRepository` にチャンク単位 ACL フィルタがなく、文書レベルのフィルタのみで実行されていた。Finding ID: `ADV-001`（重大度 P1） |
| **根本原因** | `document_chunks` 側条件の未併用。文書単位の ACL だけでは、同一文書内の特定チャンクに異なる制約を適用する要件に対応できない。 |
| **是正措置** | チャンク単位 ACL 条件を追加し、文書レベル + チャンクレベルの二重フィルタリングを実装。 |
| **検証証明** | `RagQueryServiceTest` PASS。修正後クロス監査で確認。 |

#### 事象 2-2: ADV-002 — RagQueryService principal 必須項目検証不足

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-11 / Phase 1 事前監査 / `qwen4-unbound-128k:latest (IQ4_XS)` |
| **エラー/所見** | `RagQueryService` で `username`/`deptCode` の null/空検証が不足していた。Finding ID: `ADV-002`（重大度 P1） |
| **根本原因** | `principal` 必須項目検証の欠如。null や空文字列が渡された場合の防御がない。 |
| **是正措置** | `principal` 検証（null・空文字列チェック）を追加し、不正入力時に明確な例外を送出。 |
| **検証証明** | `RagQueryServiceTest` PASS。修正後クロス監査で確認。 |

#### 事象 2-3: サニタイズ — 設定ファイル固定文字列と正規表現抵触

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-11 / `verify_sanitization.ps1` 実行時 |
| **エラー/所見** | `ci.yml`/`docker-compose.yml`/`application-dev.yml` のデフォルト文字列が `ExtraForbiddenPattern1` に抵触。`project_manifest.json` の厳格正規表現 `(?!\\$)(?!ci_test_password\\b)[^\\s\"\u0027]+` が過剰許容。 |
| **根本原因** | 設定ファイル上の開発用デフォルト記載と、サニタイズ正規表現の免除パターンが不整合。 |
| **是正措置** | 設定ファイルの固定文字列を除去して `project_manifest.json` の厳格正規表現を維持。過剰許容の `(?!\$)` および `ci_test_password` 免除を厳格な `${VAR}` プレースホルダー強制に置換。 |
| **検証証明** | `verify_sanitization.ps1` → `FINDINGS=0` PASS。Finding Queue: `F-20261211014511-C9234F`（RESOLVED）、`F-20261211014511-D0C971`（RESOLVED）。パイプラインゲート: `20261211_014649_26996_4bef4237` → `verdict=PASS` `stage=COMPLETE`。 |

#### 事象 2-4: HITL 原子性 — ApprovalService audit_logs トランザクション外記録

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-11 / Phase 3 HITL 事後監査 / `qwen4-unbound-128k:latest (IQ4_XS)`（所要時間 `28.29s`、入力 `7365` / 出力 `2023`、`80.5 tokens/s`） |
| **エラー/所見** | `ApprovalService` の `audit_logs` 記録がトランザクション外かつ例外握りつぶしとなっており、承認状態と監査ログの原子性が欠けていた。Finding ID: `ADV-001`（重大度 P2、HITL 文脈）。P0/P1 `0` 件。 |
| **根本原因** | `recordAudit()` を `transactionOperations.execute()` の外で呼び出していた。承認状態遷移は成功するが監査ログ記録が失敗した場合、状態と監査の不整合が発生し得た。 |
| **是正措置** | `createDraft` および `transition` 内の同一トランザクションへ `recordAudit()` を統合。失敗時はロールバックするよう修正。承認状態遷移と監査記録の原子性を保証。 |
| **検証証明** | `ApprovalServiceTest`・`ApprovalControllerSecurityTest` PASS。最終クロス監査（Qwen + Claude、`run_pipeline_core.ps1 -IncludeClaude -SkipCodex`、所要時間 `99s`、コスト `$0.0569`、18 ファイル・L0~L4 全ゲート実行）→ **`PASS`**（修正後再実行にて L4 `OPEN = 0`・新規 P0/P1/P2 `0` 件）。 |

#### 事象 2-5: CI pgvector 実 DB 統合テスト

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-11 / GitHub Actions / `pgvector/pgvector:pg16` + `./gradlew check --info` |
| **エラー/所見** | CI 環境での実 DB 統合テスト（`PostgresRepositoryIntegrationTest`）を含む全テスト実行。コミット `8764218`。 |
| **根本原因** | （新規追加 — 欠陥ではなく検証項目）ローカル環境では Docker 未導入のため実 DB テストが未実行だった。CI で補完。 |
| **是正措置** | GitHub Actions ワークフローに `pgvector/pgvector:pg16` サービスコンテナを追加し、`PostgresRepositoryIntegrationTest` を含む全テストを自動実行。 |
| **検証証明** | GitHub Actions Run `48696414895`、所要時間 `58s`、Exit Code `0`、`build-and-verify` 緑。判定 **`PASS`**。 |

---

### Day 3（2026-12-14）: Phase 4 モデル抽象化・RAG品質補強（L0 + L1 FullAudit 73 ファイル）

#### 事象 3-1: Phase 4 事後検証 — L0 + L1 FullAudit 73 ファイルスキャン

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-14 / `run_pipeline_core.ps1` (`-LocalOnly -FullAudit`, `qwen4-unbound-128k:latest`) + Gradle / コミット `248d093` |
| **エラー/所見** | Phase 4 実装（プロファイル切替 `ollama`/`openai`、`PromptInjectionGuard`、出典ページ・引用メタデータ整備）の包括的品質検証。全 73 ファイル対象。 |
| **根本原因** | （新規検証 — 欠陥検出なし）Phase 4 実装の網羅的スキャンにより、新規 P0/P1/P2 欠陥がないことを確認。 |
| **是正措置** | 是正不要。L0（ビルド）+ L1（ローカル Qwen FullAudit）で全ファイルスキャン完了。3 バッチ分割 L1 スキャン実行。 |
| **検証証明** | L0: 所要時間 `21s`、L1: 所要時間 `36s`。`FILES=70 FINDINGS=0`。判定 **`PASS`**（`0 blocking P0/P1`、`0 P2/advisory`、`OPEN = 0`）。パイプラインゲート: `20261214_044210_23352_fee01cea` → `verdict=PASS` `stage=L1_LOCAL_ONLY`、`20261214_045106_20300_7530ffc9` → `verdict=PASS` `stage=L1_LOCAL_ONLY`。 |

---

### Day 4（2026-12-14）: Phase 5-1 30問評価セット & ランナー構築（事前・事後 3AI クロス監査 & Codex 指摘 4 件是正）

#### 事象 4-1: Phase 5-1 事前設計監査 — 3 モデル並列

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-14 / 事前設計監査 / `qwen4-unbound-128k:latest`（所要時間 `69.36s`、入力 `2316` / 出力 `4215`、`78 tokens/s`）+ `claude-sonnet-5-5`（所要時間 `33s`）+ `gpt-6.3-astra`（所要時間 `24s`） |
| **エラー/所見** | 30 問構造化評価データセット `rag_eval_dataset_30.json`・`EvalDatasetLoader`・`RagEvaluationRunner` 実装の設計段階での指摘。POJO DI 分離・30 問 ACL 整合・注入ガード検証に関する設計上の問題を検出。 |
| **根本原因** | 設計段階での依存性注入パターン・ACL データ整合性・プロンプトインジェクション防御の未確定事項。 |
| **是正措置** | 設計指摘を実装へ反映済み（POJO DI 分離・30 問 ACL 整合・注入ガード検証）。 |
| **検証証明** | 事後検証で全指摘が解消されることを確認（事象 4-2 参照）。 |

#### 事象 4-2: Phase 5-1 事後検証 — Codex 指摘 4 件是正 & L0 BUILD SUCCESSFUL

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-14 / 事後検証 / `run_pipeline_core.ps1` (`-IncludeClaude`, `qwen4-unbound-128k` + `claude-sonnet-5-5` + `gpt-6.3-astra`) + Gradle |
| **エラー/所見** | Codex（`gpt-6.3-astra`）が指摘した 4 件の問題。L0（ビルド）~ L2~L4（クロス監査）全ゲート実行。17 ファイル対象・3 モデル並列監査。 |
| **根本原因** | Codex 指摘 4 件（詳細は Finding Queue §4 参照: `F-20261214045737-FD61DE`, `F-20261214045737-831E1F` 等）。 |
| **是正措置** | Codex 指摘 4 件を是正済み。是正後 L0 再検証実行。 |
| **検証証明** | L0: 所要時間 `26s`、L2~L4: 所要時間 `32s`。判定 **`PASS`**（`BUILD SUCCESSFUL`）。パイプラインゲート関連: `20261214_054423_12336_98740f10` → `verdict=FAIL` `stage=L1_LOCAL_ONLY`（是正前）、`20261214_054719_5408_0d6dddc0` → `verdict=FAIL` `stage=L1_LOCAL_ONLY`（是正前）、最終的に是正後ゲート通過。 |

#### 事象 4-3: Phase 5-1 関連 Finding Queue 項目（事前是正）

Day 4 に起票され同日中に RESOLVED された Finding Queue 項目（詳細は §4 参照）:

- `F-20261214045737-FD61DE`（P1）: `RagEvaluationRunner.java:138` — `hasValidRefusal` 判定ロジック
- `F-20261214045737-831E1F`（P1）: `RagEvaluationRunner.java:167` — `passed` 判定ロジック
- `F-20261214054603-34E00F`（P1）: `build.gradle:185` — `runRagEval` が `check.dependsOn` 未組込
- `F-20261214054603-A4E7EC`（P1）: `build.gradle:181` — `evalArgs` 外部プロパティの未検証スプリット
- `F-20261214054603-5877A0`（P1）: `build.gradle:185` — `runRagEval` の `check` 依存未配線
- `F-20261214054603-0A61DC`（P1）: `RagEvaluationCli.java:163` — `writeOutput` IOException 時監査記録欠落
- `F-20261214054919-B63631`（P1）: `build.gradle:187` — シェルメタ文字ブラックリスト不備
- `F-20261214054919-3F1397`（P1）: `build.gradle:195` — `runRagEval` 入力宣言欠如（非アトミック状態）
- `F-20261214054919-45D281`（P1）: `build.gradle:179` — `runRagEval` 入力未宣言
- `F-20261214054919-04FC9C`（P1）: `RagEvaluationCli.java:170` — IOException 時 Fail-Closed 未実装
- `F-20261214055330-F5D50E`（P1）: `build.gradle:184` — `allowedArgPattern` 正規表現
- `F-20261214055330-704506`（P1）: `build.gradle:191` — `args = parsedArgs`
- `F-20261214055330-0BEA63`（P1）: `RagEvaluationCli.java:81` — 監査イベント数不一致時判定
- `F-20261214055330-DDD36D`（P1）: `RagEvaluationCli.java:284` — 出力 JSON/MD 衝突防止
- `F-20261214061539-75AD85`（P1）: `build.gradle:187` — `..` および `=/` チェック
- `F-20261214061539-BA0266`（P1）: `RagEvaluationCli.java:277` — `--output-json` パス正規化
- `F-20261214061947-4E9AE3`（P1）: `RagEvaluationCli.java:320` — 許可ルート閉じ込め
- `F-20261214062334-26FB96`（P1）: `RagEvaluationCli.java:144` — データセット入力ストリーム
- `F-20261214062334-89A588`（P1）: `RagEvaluationCli.java:245` — ディレクトリ作成

全 19 件が同日中に RESOLVED。パイプラインゲート最終結果: `20261214_062436_27800_0e876a29` → `verdict=PASS` `stage=COMPLETE`。

---

### Day 5（2026-12-14）: Phase 5-2 評価CLI・汎用エンジン還元 & Medium 6件是正（8a34d59, c943a85, CI #49233205993 & #49233193100）

#### 事象 5-1: 前提是正 — OpenAI 埋め込み次元不一致・検証範囲・call_ai.ps1（コミット ceed17e, d36954f）

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-14 / 前提是正 / CI 実行 |
| **エラー/所見** | (1) OpenAI 埋め込み呼出の次元不一致リスク（`1024` vs `1536`）。(2) `verifyZeroKorean` の `src/**/*.json`・`.agents/**` 未対象。(3) `call_ai.ps1` の AppxPackage 探索順・バージョン比較・プリセット不一致。 |
| **根本原因** | (1) `dimensions` パラメータ未送信。(2) CI/Gradle 検査対象の抜け。(3) 文字列ソートおよび旧モデル名残存。 |
| **是正措置** | (1) `OpenAiEmbeddingClient` に `dimensions` 送信を追加。(2) Gradle/CI 検査範囲を拡張。(3) `[version]` ソートと `gpt-6.3-astra` プリセット統一を適用。 |
| **検証証明** | CI Quality Gate（コミット `ceed17e` / Run `49220550153` / `1m14s`）→ **`PASS`**。Engine CI（コミット `d36954f` / Run `49219993891`）→ **`PASS`**。`PostgresRepositoryIntegrationTest` を含む全ゲート PASS。 |

#### 事象 5-2: Phase 5-2 事前設計監査 — CLI・フォーマッタ・混在チャンク・ルールパック

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-14 / 事前設計監査 / `qwen4-unbound-128k:latest` + `claude-sonnet-5-5` + `gpt-6.3-astra`（並列実行） |
| **エラー/所見** | `RagEvaluationCli`・`EvalReportFormatter`・混在チャンク（`CITE-02/04/06/08/10`）・ルールパック設計の監査。P0/P1/P2 指摘を検出。 |
| **根本原因** | パス閉じ込め・`--mode` Fail-Closed 等の設計要件が未確定。 |
| **是正措置** | P0/P1/P2 指摘を実装へ反映済み（パス閉じ込め・`--mode` Fail-Closed 等）。 |
| **検証証明** | 事後 L1~L4 クロス監査で確認（事象 5-4 参照）。 |

#### 事象 5-3: 30 問インメモリ評価（runRagEval）

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-14 / `./gradlew runRagEval`（`mode="in-memory-rbac"`） |
| **エラー/所見** | 30 問自動評価セット（部署 10 / 役職 10 / 出典 10・`CITE-02/04/06/08/10` 混在チャンク）の実行。所要時間 `24s`（Gradle 全体）、`avgLatency=2.87ms`。 |
| **根本原因** | （新規実行 — 欠陥検出なし）評価セットの全件実行により RBAC 遮断・出典精度を検証。 |
| **是正措置** | 是正不要。全 30 問 PASS。 |
| **検証証明** | **`30/30 PASS`**（遮断率 `100.00%`・出典精度 `100.00%`・監査ログ `30` 件、実 DB 未接続）。注意: `mode="in-memory-rbac"` であり `productionRepositoryVerified=false`、`liveEmbeddingVerified=false`、`liveChatVerified=false`。 |

#### 事象 5-4: Phase 5-2 事後 L1~L4 クロス監査（task-695）

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-14 / `run_pipeline_core.ps1` (`-IncludeClaude -SkipBuild -Phase "PostDiff"`) / Qwen + Claude + Codex + L3 実証反証 |
| **エラー/所見** | Phase 5-2 実装の包括的事後監査。所要時間 `2m51s`。L3 実証反証フェーズで誤検知 3 件を検出・却下。P2/Advisory 2 件を記録。 |
| **根本原因** | L3 実証反証フェーズにおける誤検知（却下済み）。残存 P2/Advisory 2 件は非ブロッキング。 |
| **是正措置** | blocking P0/P1 `0` 件確認。L3 誤検知 3 件は根拠付きで却下。P2/Advisory 2 件は許容記録。 |
| **検証証明** | 判定 **`PASS`**（`OPEN = 0`、`TOTAL = 21`）。パイプラインゲート最終結果: `20261214_062436_27800_0e876a29` → `verdict=PASS` `stage=COMPLETE` `summary=All applicable gates verified clean.` |

#### 事象 5-5: 汎用エンジン還元 — L4 誤遮断・セッション予算・キューエスケープ

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-14 / 汎用エンジン還元 事前監査 / `qwen4-unbound-128k:latest`（所要時間 `109.7s`）+ `gpt-6.3-astra`（所要時間 `126.1s`） |
| **エラー/所見** | (1) `run_pipeline_core.ps1` で L2 幻影フィルタ後の P2 のみ `FAIL` が L4 で誤遮断される事象。(2) セッション予算の単体呼出制限。(3) キュー更新時の非対象文字混入リスク。 |
| **根本原因** | (1) `findings.Count -eq 0` の `FAIL` 判定処理。(2) 単体呼出デフォルト上限。(3) キュー文字列エスケープ未適用。 |
| **是正措置** | (1) 生 `findings` 0 件の `FAIL` のみ遮断するよう是正。(2) `$runId` 単位の予算管理（単体 `-1`）。(3) `manage_finding_queue.ps1` `-SanitizeKorean`（`\uXXXX` 化）を実装。 |
| **検証証明** | Pester `72/72 PASS`・`check_engine_sync.ps1` → `STATE=SYNCED`。汎用エンジン検証: `engine.Core.Tests.ps1`（23 件）+ `engine.Features.Tests.ps1`（49 件）= **`72/72 PASS`**、`check_engine_sync.ps1 -ManifestOnly` → `STATE=SYNCED STALE=0 MODE=B FILES=37`。 |

#### 事象 5-6: Medium 6 件是正（コミット 8a34d59, c943a85）

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-14 / Medium 是正監査 / `qwen4-unbound-128k:latest (IQ4_XS)`（所要時間 `115.57s`、入力 `3456` / 出力 `7475`、`73.9 tokens/s`）+ `gpt-6.3-astra`（所要時間 `66.3s`、成果物: `audit/runs/20261214_160013_11292_codex_gpt-6.3-astra/report.txt`） |
| **エラー/所見** | 6 件の Medium 重大度問題を検出・是正。以下詳細。 |

**A1 是正:**
- **問題**: `README.md:17-18` および `AGENTS.md:53` の Phase 5 完了同期未実施。
- **原因**: ドキュメント更新漏れ。
- **是正**: `README.md:17-18` と `AGENTS.md:53` を Phase 5 完了状態に同期。

**A2 是正:**
- **問題**: `RagQueryService.java:62-145` で入力/principal 検証が `try/finally` 外にあり、検証失敗時の監査ログが欠落。`AuditLogRepository.java` および `RagEvaluationCli.java` の `userId` 型が不統一。
- **原因**: 入力検証と監査記録の境界が不明確。型不統一。
- **是正**: `RagQueryService.java:62-145` — 入力/principal 検証を `try/finally` 内へ移動し null セーフ正規化を適用。`AuditLogRepository.java` および `RagEvaluationCli.java` — `userId` を `Long` に統一。`RagQueryServiceTest.java` — `rejectsPrincipalWithBlankDepartmentAndRecordsAuditLog` および `rejectsNullRequestAndNullPrincipalAndRecordsAuditLog` テストを追加。

**B1 是正:**
- **問題**: `run_pipeline_core.ps1:1265-1270` に到達不能な `[L2 RECONCILED]` デッドコードが存在。FAIL/HOLD の一貫した遮断が未実装。
- **原因**: リファクタリング残存のデッドコード。
- **是正**: `run_pipeline_core.ps1:1265-1270` — 到達不能デッドコードを削除。FAIL/HOLD を一貫して遮断するよう修正。

**B2 是正:**
- **問題**: `run_pipeline_core.ps1:1102-1104` で `zero_korean_scan=true` 時の L1 enqueue に `-SanitizeKorean` が未適用。
- **原因**: 韓国語文字スキャン有効時のエスケープ処理漏れ。
- **是正**: `run_pipeline_core.ps1:1102-1104` — `zero_korean_scan=true` 時に `-SanitizeKorean` を追加。

**B3 是正:**
- **問題**: `call_ai.ps1:70` の `MaxCloudCallsPerSession` デフォルトが `-1`（無制限）であり、暴走リスク。
- **原因**: デフォルト上限未設定。
- **是正**: `call_ai.ps1:70` — `MaxCloudCallsPerSession` デフォルトを `-1` から `20` に変更。

**B4 是正:**
- **問題**: `manage_finding_queue.ps1:90-97` で `ConvertTo-EscapedKorean` が `ConvertTo-Json` の前に実行され、`\\uXXXX` の二重エスケープが発生。
- **原因**: エスケープ処理の順序誤り。
- **是正**: `manage_finding_queue.ps1:90-97` — `ConvertTo-EscapedKorean` を `ConvertTo-Json` の後（`Write-QueueAtomic` 内）へ移動。`engine.Core.Tests.ps1` — ラウンドトリップ検証および `cap=20` テストを更新。

**検証証明（事象 5-6 全体）:**
- `.\gradlew.bat runRagEval` → `30/30 PASS`（遮断率 `100.00%`、出典精度 `100.00%`、`avgLatency=3.77ms`、`auditLogs=30`）
- `.\gradlew.bat test --tests *RagQueryServiceTest verifyZeroKorean verifySanitization` → `BUILD SUCCESSFUL`（`15s`）
- Pester → `101/101 PASS`（`194.06s`）
- `check_engine_sync` → `STATE=SYNCED STALE=0 FILES=37`
- CI Quality Gate #49233205993（sha=`8a34d59`）→ **成功**（`58s`）、URL: https://github.com/KBG183/RBAC-ai-assistant/actions/runs/49233205993
- Engine CI #49233193100（sha=`c943a85`）→ **成功**（pwsh `4m12s`, powershell `4m25s`）、URL: https://github.com/KBG183/universal-audit-core/actions/runs/49233193100

---

## 3. audit/runs/ 日次・モデル別 AI 監査実行集計（2026-12-10 ~ 2026-12-14）

全 AI 監査実行ディレクトリ総数: **146**

| 日付 | モデル | ラン数 | PASS | WARN | FAIL | OTHER | 生 Finding 数 |
|---|---|---|---|---|---|---|---|
| 2026-12-10 | unknown (claude-sonnet-5-5) | 1 | 0 | 0 | 1 | 0 | 11 |
| 2026-12-10 | unknown (qwen4-35b-96k:latest) | 1 | 1 | 0 | 0 | 0 | 0 |
| 2026-12-11 | unknown (claude-sonnet-5-5) | 2 | 1 | 0 | 1 | 0 | 2 |
| 2026-12-11 | unknown (qwen4-unbound-128k:latest) | 16 | 10 | 4 | 2 | 0 | 20 |
| 2026-12-14 | unknown (claude-sonnet-5-5) | 18 | 3 | 0 | 15 | 0 | 39 |
| 2026-12-14 | unknown (gpt-6.3-astra) | 13 | 0 | 0 | 10 | 3 | 42 |
| 2026-12-14 | unknown (qwen4-35b-96k:latest) | 6 | 6 | 0 | 0 | 0 | 0 |
| 2026-12-14 | unknown (qwen4-unbound-128k:latest) | 89 | 47 | 13 | 25 | 4 | 167 |
| **合計** | — | **146** | **68** | **17** | **54** | **7** | **281** |

---

## 4. Finding Queue 全件追跡台帳（audit/finding_queue.json: 21 件）

全項目総数: **21 件**（全件 RESOLVED）

| # | Finding ID | 状態 | 重大度 | 対象ファイル:行 | カテゴリ | 内容要約 |
|---|---|---|---|---|---|---|
| 1 | `F-20261211014511-C9234F` | RESOLVED | MEDIUM | `project_manifest.json:109` | sanitization-regex-bypass | 過剰許容の `(?!\$)` および `ci_test_password` 免除を厳格な `${VAR}` プレースホルダー強制に置換。 |
| 2 | `F-20261211014511-D0C971` | RESOLVED | P1 | `project_manifest.json:109` | AUDIT | `(?!\\$)(?!ci_test_password\\b)[^\\s\"\u0027]+` 正規表現の是正。 |
| 3 | `F-20261214045737-FD61DE` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/eval/RagEvaluationRunner.java:138` | AUDIT | `boolean hasValidRefusal = !answer.isBlank() && !leakedAnswerContent;` 判定ロジック是正。 |
| 4 | `F-20261214045737-831E1F` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/eval/RagEvaluationRunner.java:167` | AUDIT | `boolean passed = meetsMinCitations && allCitationsAuthorized && hasExactMatch;` 判定ロジック是正。 |
| 5 | `F-20261214054603-34E00F` | RESOLVED | P1 | `build.gradle:185` | contract-integrity-check-dep | `runRagEval` タスクが `check.dependsOn` 未組込。`gradle check` で 30 件 RBAC RAG 評価が自動実行されない問題。 |
| 6 | `F-20261214054603-A4E7EC` | RESOLVED | P1 | `build.gradle:181` | INFRA_QA-1.2 | 外部プロパティ `evalArgs` がホワイトリスト検証なしで空白スプリットされ JavaExec 引数に直接渡されていた。 |
| 7 | `F-20261214054603-5877A0` | RESOLVED | P1 | `build.gradle:185` | INFRA_QA-2.1 | `runRagEval` タスクが `check` タスク依存チェーンに未配線。手動起動のみで標準ビルドで強制されない。 |
| 8 | `F-20261214054603-0A61DC` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/eval/RagEvaluationCli.java:163` | pack_ai-rag-rbac-4.2 | `writeOutput` が IOException 時に `EXIT_IO_ERROR` を返すのみで監査記録を出力しない。ルールパック §4.2 違反。 |
| 9 | `F-20261214054919-B63631` | RESOLVED | P1 | `build.gradle:187` | boundary-encoding-bypass | シェルメタ文字ブラックリストが括弧・波括弧・バックスラッシュ・クォート・改行を欠落。`--dataset=\`cmd\`` 等が未検出。 |
| 10 | `F-20261214054919-3F1397` | RESOLVED | P1 | `build.gradle:195` | fail-open-non-atomic-state | `runRagEval` が `check` 依存に追加されたが入力（inputs）未宣言。Gradle の up-to-date 判定が不正確。 |
| 11 | `F-20261214054919-45D281` | RESOLVED | P1 | `build.gradle:179` | INFRA_QA-2.1 | `runRagEval` が固定出力ディレクトリを宣言するが入力（データセットリソース・evalArgs・メインクラスパススナップショット）を未宣言。 |
| 12 | `F-20261214054919-04FC9C` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/eval/RagEvaluationCli.java:170` | pack_ai-rag-rbac §4.2 | IOException 発生時、CLI は Fail-Closed ではなくサイレント成功となる。監査捕捉完全性の強制が必要。 |
| 13 | `F-20261214055330-F5D50E` | RESOLVED | P1 | `build.gradle:184` | AUDIT | `def allowedArgPattern = ~/^--(dataset\|mode\|output-json\|output-md\|fail-on-threshold\|threshold-unauthorized\|threshold-citation)=[A-Za-z0-9_.:\/\\-]+$/` 正規表現是正。 |
| 14 | `F-20261214055330-704506` | RESOLVED | P1 | `build.gradle:191` | AUDIT | `args = parsedArgs` — 引数渡しの是正。 |
| 15 | `F-20261214055330-0BEA63` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/eval/RagEvaluationCli.java:81` | AUDIT | `if (report.failedCases() == 0 && capturedAuditEvents.size() != dataset.cases().size())` — 監査イベント数不一致時の判定是正。 |
| 16 | `F-20261214055330-DDD36D` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/eval/RagEvaluationCli.java:284` | AUDIT | `if (outputJson.equals(outputMd))` — 出力 JSON/MD 衝突防止チェック是正。 |
| 17 | `F-20261214061539-75AD85` | RESOLVED | P1 | `build.gradle:187` | AUDIT | `if (!(token ==~ allowedArgPattern) \|\| token.contains('..') \|\| token.contains('=/'))` — 引数検証強化。 |
| 18 | `F-20261214061539-BA0266` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/eval/RagEvaluationCli.java:277` | AUDIT | `case "--output-json" -> outputJson = Paths.get(value).toAbsolutePath().normalize();` — パス正規化是正。 |
| 19 | `F-20261214061947-4E9AE3` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/eval/RagEvaluationCli.java:320` | AUDIT | `if (!candidate.startsWith(reportsRoot) && !candidate.startsWith(tempRoot))` — 許可ルート閉じ込め是正。 |
| 20 | `F-20261214062334-26FB96` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/eval/RagEvaluationCli.java:144` | AUDIT | `try (InputStream in = Files.newInputStream(Paths.get(datasetArg)))` — データセット入力ストリーム是正。 |
| 21 | `F-20261214062334-89A588` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/eval/RagEvaluationCli.java:245` | AUDIT | `Files.createDirectories(parent);` — ディレクトリ作成是正。 |

---

## 5. パイプラインゲート実行アーカイブ（audit/evidence/*: 24 件）

全パイプラインゲート実行総数: **24 件**

| # | runId | 判定 | ステージ | 要約 |
|---|---|---|---|---|
| 1 | `20261211_013600_18712_c7a7d2ac` | ERROR | ABORTED | — |
| 2 | `20261211_014045_15532_5134b89c` | ERROR | ABORTED | — |
| 3 | `20261211_014105_11980_841b63cc` | ERROR | ABORTED | — |
| 4 | `20261211_014125_25164_c6e1b564` | ERROR | ABORTED | — |
| 5 | `20261211_014138_19596_184b9233` | ERROR | ABORTED | — |
| 6 | `20261211_014335_7548_c774f8c3` | FAIL | L4_QUEUE_LOCKED | — |
| 7 | `20261211_014649_26996_4bef4237` | **PASS** | COMPLETE | All applicable gates verified clean. |
| 8 | `20261214_044152_9448_f7b7d407` | ERROR | ABORTED | — |
| 9 | `20261214_044159_12268_409ef014` | ERROR | ABORTED | — |
| 10 | `20261214_044210_23352_fee01cea` | **PASS** | L1_LOCAL_ONLY | Verified clean of P0/P1 by local Qwen in LocalOnly mode. |
| 11 | `20261214_045106_20300_7530ffc9` | **PASS** | L1_LOCAL_ONLY | Verified clean of P0/P1 by local Qwen in LocalOnly mode. |
| 12 | `20261214_045306_3188_a067cddb` | FAIL | L4_QUEUE_LOCKED | — |
| 13 | `20261214_045454_18012_7fbf6be5` | FAIL | L4_QUEUE_LOCKED | — |
| 14 | `20261214_045843_28832_8b7037a5` | FAIL | L4_QUEUE_LOCKED | — |
| 15 | `20261214_054349_9492_bebc5104` | ERROR | ABORTED | — |
| 16 | `20261214_054423_12336_98740f10` | FAIL | L1_LOCAL_ONLY | LocalOnly gate failed (verdict=FAIL, blocking=4, advisory=8, exit=1). |
| 17 | `20261214_054719_5408_0d6dddc0` | FAIL | L1_LOCAL_ONLY | LocalOnly gate failed (verdict=FAIL, blocking=4, advisory=8, exit=1). |
| 18 | `20261214_055056_14280_7210ea67` | FAIL | L4_QUEUE_LOCKED | — |
| 19 | `20261214_055434_4352_ae890f80` | ERROR | L2_INCOMPLETE | — |
| 20 | `20261214_060007_12344_086417f5` | FAIL | L4_QUEUE_LOCKED | — |
| 21 | `20261214_061458_27680_100942b4` | FAIL | L4_QUEUE_LOCKED | — |
| 22 | `20261214_061643_10628_6fb234f4` | FAIL | L4_QUEUE_LOCKED | — |
| 23 | `20261214_062035_16212_1182ade5` | FAIL | L4_QUEUE_LOCKED | — |
| 24 | `20261214_062436_27800_0e876a29` | **PASS** | COMPLETE | All applicable gates verified clean. |

**集計:**
- PASS: 4 件（#7, #10, #11, #24）
- FAIL: 11 件（#6, #12, #13, #14, #16, #17, #18, #20, #21, #22, #23）
- ERROR: 9 件（#1, #2, #3, #4, #5, #8, #9, #15, #19）

最終ゲート結果（各日の最終実行）:
- Day 2（2026-12-11）最終: `20261211_014649_26996_4bef4237` → **PASS**
- Day 3~5（2026-12-14）最終: `20261214_062436_27800_0e876a29` → **PASS**

---

## 6. 未検証スコープおよび残存制約

以下の項目は Day 5 時点において未検証であり、Phase 6（Day 6 ~ Day 10）での検証が計画されている。

### 6-1. ローカル実機環境制約

| 未検証項目 | 制約理由 | 計画検証日 |
|---|---|---|
| `AiAssistantApplicationTests.contextLoads()` | ローカル環境に Docker CLI 未導入・ローカル PostgreSQL 未起動のため、Spring Boot アプリケーションコンテキストの完全ロードテストが未実行。 | Phase 6 Day 6 |
| 実機 PostgreSQL（`pgvector`）結合 E2E テスト | 同上。実 DB でのベクトル類似度検索・RBAC フィルタリングの結合検証が未実施。CI 上では `pgvector/pgvector:pg16` で検証済み（Run `48696414895`）だが、ローカル実機での再現未確認。 | Phase 6 Day 6 |
| 実機 Ollama（`bge-m3`）埋め込みモデル結合 E2E テスト | ローカル環境に Ollama サーバー未起動のため、実埋め込みモデルでの End-to-End 質疑応答が未実施。 | Phase 6 Day 6 |

### 6-2. runRagEval の in-memory-rbac モード制約

`runRagEval` は `mode="in-memory-rbac"` で実行されており、以下のフラグが `false` である:

| フラグ | 意味 | 影響 |
|---|---|---|
| `productionRepositoryVerified=false` | 実 DB（PostgreSQL + pgvector）でのリポジトリ動作が未検証。インメモリ実装でのみ 30/30 PASS を確認。 | 実 DB 固有の SQL 方言・トランザクション・インデックス動作が未カバー。 |
| `liveEmbeddingVerified=false` | 実埋め込み API（Ollama `bge-m3` または OpenAI）でのベクトル生成が未検証。 | 埋め込み次元・正規化・類似度計算の実機動作が未カバー。 |
| `liveChatVerified=false` | 実 LLM（`qwen4-unbound-128k` または OpenAI）での応答生成が未検証。 | LLM 出力の非決定性・プロンプトインジェクション防御の実機動作が未カバー。 |

### 6-3. Phase 6 検証計画（参考）

- **Day 6~7**: シードユーザー（`V2__seed.sql` または `dev` プロファイル）導入、`pgvector` + `bge-m3` + `qwen4-unbound-128k` 実機質疑応答ログ、同時承認競合（2 件同時 approve → `200` / `409`）再現結果、プロンプトインジェクション防御テスト結果。
- **Day 9~10**: `要求 → RBAC → pgvector → HITL` 構成フロー図および API リクエスト/レスポンス JSON 例。`qa-profile.json` の実タグに合わせたモデル名表記最終確定。
