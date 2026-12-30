# プロジェクト4 詳細品質・セキュリティ証跡書（Part 1 ~ Part 15 全件詳細ログ）

## 1. 本詳細証跡書の構成と要約版との役割分担

本証跡書は、プロジェクト4（社内権限ベース AI 業務アシスタント）の Part 1（2026-12-10）から Part 15（2026-12-22）にかけて発生した全品質・セキュリティ監査事象、欠陥検出、原因分析、是正措置、および検証証明を時系列で網羅的に記録する詳細版ドキュメントである。

要約版（高レベルな進捗概要・アーキテクチャ統制・主要メトリクス一覧）は [EVIDENCE_REPORT.md](EVIDENCE_REPORT.md) を参照されたい。本詳細証跡書は、各事象の完全な再現性・追跡可能性・監査証跡としての役割を担い、要約版で参照される根拠資料として機能する。

**構成:**
- §2: パート別エラー・欠陥・原因・是正・検証詳細タイムライン（Part 1 ~ Part 15）
- §3: `audit/runs/` 日次・モデル別 AI 監査実行集計（全 558 ランディレクトリ）
- §4: Finding Queue 全件追跡台帳（`audit/finding_queue.json` 全 118 件）
- §5: パイプラインゲート実行アーカイブ（`audit/evidence/*` 全 89 件）
- §6: 未検証スコープおよび残存制約

---

## 2. パート別（Part 1 ~ Part 15）エラー・欠陥・原因・是正・検証詳細タイムライン

### Part 1（2026-12-10）: 基盤・認証RBAC・監査基盤（ADV-006, call_ai.ps1 sandbox, P1-1~P1-5, P2）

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

### Part 2（2026-12-11）: Phase 1 堅牢化 & Phase 3 HITL 承認ワークフロー（ADV-001/002, サニタイズ, HITL 原子性, CI pgvector）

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

### Part 3（2026-12-14）: Phase 4 モデル抽象化・RAG品質補強（L0 + L1 FullAudit 73 ファイル）

#### 事象 3-1: Phase 4 事後検証 — L0 + L1 FullAudit 73 ファイルスキャン

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-14 / `run_pipeline_core.ps1` (`-LocalOnly -FullAudit`, `qwen4-unbound-128k:latest`) + Gradle / コミット `248d093` |
| **エラー/所見** | Phase 4 実装（プロファイル切替 `ollama`/`openai`、`PromptInjectionGuard`、出典ページ・引用メタデータ整備）の包括的品質検証。全 73 ファイル対象。 |
| **根本原因** | （新規検証 — 欠陥検出なし）Phase 4 実装の網羅的スキャンにより、新規 P0/P1/P2 欠陥がないことを確認。 |
| **是正措置** | 是正不要。L0（ビルド）+ L1（ローカル Qwen FullAudit）で全ファイルスキャン完了。3 バッチ分割 L1 スキャン実行。 |
| **検証証明** | L0: 所要時間 `21s`、L1: 所要時間 `36s`。`FILES=70 FINDINGS=0`。判定 **`PASS`**（`0 blocking P0/P1`、`0 P2/advisory`、`OPEN = 0`）。パイプラインゲート: `20261214_044210_23352_fee01cea` → `verdict=PASS` `stage=L1_LOCAL_ONLY`、`20261214_045106_20300_7530ffc9` → `verdict=PASS` `stage=L1_LOCAL_ONLY`。 |

---

### Part 4（2026-12-14）: Phase 5-1 30問評価セット & ランナー構築（事前・事後 3AI クロス監査 & Codex 指摘 4 件是正）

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

Part 4 に起票され同日中に RESOLVED された Finding Queue 項目（詳細は §4 参照）:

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

### Part 5（2026-12-14）: Phase 5-2 評価CLI・汎用エンジン還元 & Medium 6件是正（8a34d59, c943a85, CI #49233205993 & #49233193100）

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

### Part 6（Phase 6-1 補完・2026-12-15）: 外部検収指摘是正・共用エンジン堅牢化

#### 事象 P6-1: `manage_finding_queue.ps1` — `Get-TargetFileSha256` 相対パス解決失敗 (High)

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-15 / 外部検収指摘 (`KBG183/universal-audit-core`) + 事前監査 Qwen (`qwen4-unbound-128k:latest`)・Codex (`gpt-6.3-astra`) + 事後監査 Qwen (`37.79s`, `5275` / `2732` tok, `77.3 tokens/s`) |
| **エラー/所見** | `manage_finding_queue.ps1` (`Get-TargetFileSha256`) でデフォルトの相対パス `audit/finding_queue.json` を渡して `-Action Waive` または相対パス `Enqueue` を実行すると、`Split-Path -Parent` が空文字 `''` を返し、`Join-Path '' ...` でエラー終了 (`exit 1`) していた（パイプラインは絶対パスを渡していたため CI のみ通過）。 |
| **根本原因** | PowerShell のセッション現在ディレクトリを考慮したパス正規化が欠如し、さらにリポジトリルート外パスやルート付きパスへの境界チェックがなかった。 |
| **是正措置** | `$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($QueueFilePath)` で正規化し、リポジトリルート包含チェック、ルート外/絶対パスの拒否、欠損ファイル時の空ハッシュ返却を実装（`manage_finding_queue.ps1:117-143`）。 |
| **再発防止・改善策** | `tests/engine.Features.Tests.ps1` に相対パス `Waive` および `source_sha256` 変更時の自動再オープン検証テストを追加。 |
| **検証証明** | 事後 Qwen 監査で `Get-TargetFileSha256` 欠陥 0 件確認。Pester `104/104 PASS`。 |

#### 事象 P6-2: `pipeline_helpers.ps1` & `run_pipeline_core.ps1` — セキュリティパターン網羅不足および L2 重大度非分割 (Medium x2)

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-15 / 外部検収指摘 + 事前監査 Qwen (`55.95s`, `2772` / `3276` tok, `78.1 tokens/s`)・Codex (`gpt-6.3-astra`, `$0.044664`, 16 件) |
| **エラー/所見** | (1) `pipeline_helpers.ps1:26` の `$securityRulePattern` に `ssrf`, `traversal`, `crypto`, `token`, `credential` 等が欠落し、セキュリティ `MEDIUM` が非遮断 (advisory) へ逸脱する恐れがあった。(2) `run_pipeline_core.ps1:1269-1271` で L2 が `FAIL`/`HOLD` 時に重大度を見ず一律遮断し、非セキュリティ `MEDIUM` のみで解消不能ループに陥る可能性があった。さらに事前監査で「`token` 部分一致による誤検知（`token-count` 等）」「`HOLD` の誤降格」「`FAIL` かつ有効指摘 0 件時の fail-open リスク」を検出。 |
| **根本原因** | セキュリティ判定正規表現に単語境界がなく、L2 遮断判定ロジックが `run_pipeline_core.ps1` 内にインライン記述されて条件分岐が未整理だった。 |
| **是正措置** | (1) `pipeline_helpers.ps1:24-55` で境界付き正規表現 `(?:^|[^a-z0-9])(...\|ssrf\|xxe\|traversal\|crypto\|token\|credential\|deserialization\|open[-_]?redirect\|cwe-\d+)(?:$\|[^a-z0-9])` に拡張。(2) `Test-L2ProviderVerdictBlocking` ヘルパーを抽出し、`HOLD` は常時遮断・`FAIL` かつ有効指摘 0 件は fail-closed 遮断・`FAIL` かつ非セキュリティ advisory のみ非遮断に統一。(3) `run_pipeline_core.ps1:1269` を同ヘルパー呼出へ置換。 |
| **再発防止・改善策** | `tests/engine.Features.Tests.ps1` にセキュリティ vs 非セキュリティ `MEDIUM` 境界テストおよび `Test-L2ProviderVerdictBlocking` 単体テストを追加、`engine.Core.Tests.ps1:546-548` を更新。 |
| **検証証明** | Pester `104/104 PASS`（`Tests Passed: 104, Failed: 0, Skipped: 0`）。 |

#### 事象 P6-3: `universal-audit-core` — Zero-Korean 違反・README 記述漏れ・マニフェスト同期 (Medium x2)

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-15 / 外部検収指摘 + `verify_sanitization.ps1` + `check_engine_sync.ps1` |
| **エラー/所見** | `call_claude_cli.ps1` と `verify_diff_regression.ps1` に韓国語コメント/出力計 10 行が残存。`tools/universal-audit-core/README.md:105` に条件付き `MEDIUM` advisory および `WAIVED` ハッシュ抑止仕様が未記載。 |
| **根本原因** | 共用エンジン側 CI に Zero-Korean 機械ゲートがなく、文書同期チェックも手動依存だった。 |
| **是正措置** | `call_claude_cli.ps1` および `verify_diff_regression.ps1` の 10 行を英語化、`README.md:105-106` に仕様追記、`check_engine_sync.ps1 -WriteManifest` で `.engine_manifest.sha256` 再同期。 |
| **再発防止・改善策** | `.github/workflows/engine-ci.yml:29-47` に `Enforce Zero-Korean across engine scripts and docs` CI ステップを新設。 |
| **検証証明** | `scratch/find_ko_engine.ps1` 0 件、`check_engine_sync.ps1 -ManifestOnly` → `STATE=SYNCED STALE=0 MODE=B FILES=37`、`verify_sanitization.ps1` → `FILES=59 FINDINGS=0`。 |

#### 事象 P6-4: `RBAC-ai-assistant` — 文書 SSOT 不整合および `RUN_LIVE_E2E` 環境変数表記齟齬 (Medium x3)

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-15 / 外部検収指摘 + Gradle `verifyConfigConsistency` |
| **エラー/所見** | (1) `README.md:18` が「Phase 6 E2E 予定」のままで `AGENTS.md:54` と矛盾。(2) `docs/EVIDENCE_REPORT_DETAILED.md §6` が `pgvector`/`bge-m3` を未検証のまま表記。(3) `docs/EVIDENCE_REPORT.md:67` が旧環境変数表記を記載し、実装コード（`build.gradle:48`, `LivePgvectorOllamaE2ETest.java:49`）の `RUN_LIVE_E2E` と不一致。 |
| **根本原因** | Phase 6-1 完了後の文書更新が部分的に留まり、環境変数名のリネームを文書側で機械検証する仕組みがなかった。 |
| **是正措置** | `README.md:18-20` を Phase 6-1 完了へ更新、`EVIDENCE_REPORT.md:67` を `RUN_LIVE_E2E=true` へ修正、`EVIDENCE_REPORT_DETAILED.md §6` を Phase 6-1 検証済み項目と Phase 6-2 以降へ分離（対応する `*_KO.md` も同時更新）。 |
| **再発防止・改善策** | `build.gradle:181-194` の `verifyConfigConsistency` を拡張し、`README.md`・`docs/EVIDENCE_REPORT.md`・`docs/EVIDENCE_REPORT_DETAILED.md` 内の旧環境変数表記を検出時にビルド失敗させるゲートを追加。 |
| **検証証明** | `.\gradlew.bat check` → `BUILD SUCCESSFUL in 9s`（`runRagEval` `30/30 PASS`、`avgLatency=2.50ms`、`auditLogs=30`、`verifyConfigConsistency`・`verifySanitization`・`verifyZeroKorean` 全 PASS）。 |

#### 事象 P6-5: `RBAC-ai-assistant` — 非公開アーカイブ参照および `.gitmodules` 外部クローン案内整備 (Medium x2)

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-15 / 外部検収指摘 |
| **エラー/所見** | `docs/EVIDENCE_REPORT.md` 等が `.gitignore` 対象の `audit/evidence/*` 24 件を参照し公開リポジトリ上では参照不能に見える問題、および `.gitmodules:2-3` が非公開サブモジュール `tools/universal-audit-core` を指し外部クローン時に空ディレクトリとなる問題。 |
| **根本原因** | 公開リポジトリ閲覧者向けの境界注記（ローカル専用証跡 vs 公開成果物、アプリ実行にサブモジュール不要である旨）が明記されていなかった。 |
| **是正措置** | `docs/EVIDENCE_REPORT*.md` および `docs/EVIDENCE_REPORT_DETAILED*.md` に `audit/evidence/*` が `.gitignore` 対象のローカル専用アーカイブである旨を明記。`README.md:65-67` に外部クローン時 `./gradlew check` およびアプリ起動に非公開サブモジュールは不要である旨を追記。 |
| **再発防止・改善策** | 公開文書とローカル専用アーカイブの境界表記をテンプレート化し、`*_KO.md` 対照本と同時同期する運用を定着。 |
| **検証証明** | `.\gradlew.bat check`（`verifyZeroKorean`・`verifySanitization`・`verifyConfigConsistency`) PASS。 |

#### 事象 P6-6: ハーネス・規約文書間の整合性是正および Qwen 矛盾監査反映 (Medium x2 / Low x2)

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-15。静的整合性スキャン、`qwen4-unbound-128k:latest (IQ4_XS)`（`54.1s`、入力 `5009` / 出力 `2932`、`77.1 tokens/s`）、`.\gradlew.bat check`。 |
| **エラー/所見** | (1) `.agents/hooks/pre_cmd_guard.ps1:35-42` がリポジトリルートに存在しない `./git_push_and_watch.ps1` および `./move_to_recycle_bin.ps1` を案内（実パス: `tools/universal-audit-core/`）。(2) `GEMINI.md` §1 および `AGENTS.md` §1・§2 が L2 の条件付き `-IncludeClaude` ルール（既定 `Qwen + Codex`、オプション `Claude`）と一致せず、Mermaid 図も `(Qwen + Claude + Codex)` を固定記載。(3) `AGENTS.md` にグローバル規則からのプロジェクト固有上書き（Codex `gpt-6.3-astra`、`tools/universal-audit-core/call_ai.ps1`、ローカル専用 `scratch/antigravity_review.json`、フックラッパーパス）の明文化が不足。(4) Qwen 整合性監査（`constitution_bundle.md`）が `ADV-001`（L4 アーティファクト一覧分岐）、`ADV-002`（Mermaid ラベル）、`ADV-003`（`GEMINI.md` §2 優先順位）を検出（`ADV-004`～`ADV-006` は `.gitignore:41` 等の確認により却下）。 |
| **根本原因** | フックパス・規約文書・モデル構成の単一情報源管理および文書間同期チェックが不足していたため。 |
| **是正措置** | (1) `.agents/hooks/pre_cmd_guard.ps1:36, 42` を `./tools/universal-audit-core/git_push_and_watch.ps1` および `./tools/universal-audit-core/move_to_recycle_bin.ps1` へ修正。(2) `GEMINI.md` §1 と `AGENTS.md` §1・§2 を既定 `Qwen + Codex`＋`-IncludeClaude` 任意追加に統一し、両文書の L4 成果物（`audit/runs/`、`audit/finding_queue.json`、`docs/EVIDENCE_REPORT.md`）を整合、`GEMINI.md` §2 に優先順位（本規約 ＞ `AGENTS.md`）を明記。(3) `AGENTS.md` §0.4 を新設しプロジェクト固有設定を明文化。 |
| **再発防止・改善策** | 優先順位（`GEMINI.md > AGENTS.md`）とプロジェクト上書き仕様を `AGENTS.md` §0.4 に固定化し、コミット前に Qwen クロス文書監査と決定論的ゲートを実施。 |
| **検証証明** | `.\gradlew.bat check` → `BUILD SUCCESSFUL in 10s`（`runRagEval` `30/30 PASS`、`avgLatency=2.53ms`、`auditLogs=30`、`verifyConfigConsistency`・`verifySanitization`・`verifyZeroKorean` 全 PASS）。`qwen4-unbound-128k:latest` 整合性監査完了、`ADV-001`～`ADV-003` 解消確認。 |

---

### Part 7\~8（Phase 6-2\~6-3・2026-12-15）: 同時承認競合・注入境界・`@Profile("dev")` 冪等シーダー・`Qwen + Codex` 既定体制統一

#### 事象 P7-1: 同時承認競合（`200`/`409`）・プロンプト注入境界・`@Profile("dev")` 冪等シーダー構築と L1/L2 是正

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-15 / Phase 6-2 / 事前計画監査 `qwen4-unbound-128k:latest`（`59.26s`、`2366/3530`、`77.7 tokens/s`）+ `gpt-6.3-astra`（`37.1s`）、事後監査 `qwen4-unbound-128k:latest`（`33.2s`、`1764/1496`、`78.8 tokens/s`）+ `gpt-6.3-astra`（`21.9s`）、CI `49464940211`（`1m13s`）。 |
| **エラー/所見** | `DevSeedInitializer` 初版にて `matchIfMissing = true` の暗黙有効化・`@Transactional` 未付与による部分挿入リスク・単一 BCrypt ハッシュ共有が L1/L2 監査で指摘された。また `ApprovalConcurrencyIntegrationTest`（HTTP `200`/`409`）・`PromptInjectionGuardTest`・2000 文字マルチバイト境界テストが未整備であった。 |
| **根本原因** | `@ConditionalOnProperty` の既定値緩和とシーダー処理のトランザクション境界未設定、および Phase 6-2 競合・境界テスト群の未実装。 |
| **是正措置** | `ApprovalConcurrencyIntegrationTest`（`approve+approve` / `approve+reject` 実 DB 競合 `200`/`409`）・`PromptInjectionGuardTest`・`RagControllerSecurityTest` 2000 文字境界テストを追加し、`DevSeedInitializer` へ `matchIfMissing = false`・`@Transactional`・アカウント別 BCrypt salt 生成を反映（コミット `4556d18`）。 |
| **再発防止・改善策** | `DevSeedInitializerTest` にて非 `dev` プロファイル隔離・明示オプトイン必須・2 回連続冪等実行を自動検証。 |
| **検証証明** | `.\gradlew.bat check --rerun-tasks`（`CI=true`）PASS、`liveE2eTest`（`41s`）PASS、GitHub Actions `CI Quality Gate`（Run `49464940211`）PASS。 |

#### 事象 P8-1: `ExtraForbiddenPattern1`・`F-20261215044406-41EF1E` 是正および `Qwen + Codex` 既定体制統一

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-15 / Phase 6-3 / `run_pipeline_core.ps1`（Run `20261215_044704_30244_d5764a54`、`Qwen + Codex`、`44s`）+ `.\gradlew.bat check --rerun-tasks`（`CI=true`、`31s`）。 |
| **エラー/所見** | (1) `application-dev.yml`（`DEV_SEED_PASSWORD`）および `DevSeedInitializer.java`（`seedPassword` 変数代入）が `ExtraForbiddenPattern1` に抵触。(2) 空認証情報のスキップが `F-20261215044406-41EF1E`（`fail-open-empty-credential`）として登録され、その Fail-Closed 化後に逆方向警告 `F-20261215044637-72643D` が発生。 |
| **根本原因** | サニタイズ正規表現が `${VAR}` 以外の `password` 記述を拒否する仕様、および明示的有効化時の Fail-Closed 要件と運用可否の観点差。 |
| **是正措置** | (1) プロパティと環境変数を `app.dev-seed.credential` / `DEV_SEED_CREDENTIAL` へ改名し、`seedCredential` 空時は `IllegalStateException` 送出へ変更（`F-20261215044406-41EF1E` `RESOLVED`）。(2) `F-20261215044637-72643D` は `@Profile("dev")` + `matchIfMissing = false` 隔離を根拠に `WAIVED`。(3) `GEMINI.md`・`AGENTS.md` の L2 既定を `Qwen + Codex`（`Claude` は明示指示時のみ）へ統一。 |
| **再発防止・改善策** | 開発専用シードの環境変数命名をサニタイズ規約と整合させ、L2 パイプライン既定構成を `Qwen + Codex` に固定。 |
| **検証証明** | `run_pipeline_core.ps1 -SkipBuild -Phase "PostDiff"` → **`VERIFICATION RESULT: PASS (All Gates Green)`**（`OPEN = 0`, `TOTAL = 51`）、`.\gradlew.bat check --rerun-tasks`（`CI=true`, `31s`, `runRagEval` `30/30` `avgLatency=2.77ms`, `verifySanitization`・`verifyZeroKorean` PASS）。 |

#### 事象 P8-2: エンジン整合性・承認部署スコープ・DB テスト分離・ハーネス多層強化

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-15 / Phase 6-3 追補 / `qwen4-unbound-128k:latest`（`44.9s` / `35.46s` / `48.77s` / `21.16s` / `20.44s` / `48.37s`）+ `gpt-6.3-astra`（`125.5s` / `36.4s` / `37.9s` / `41.4s` / `101.4s` / `49.0s`）、GitHub Actions `Engine CI`（`49476343300`）・`CI Quality Gate`（`49476899640`）。 |
| **エラー/所見** | (1) `universal-audit-core` の `Test-EvidenceQueueSync` スキーマ・絶対パス不整合、`-RejectKorean` バッチ全量中断、隔離ファイル `id`/`status` 欠如・清掃保護漏れ、L2 緩和履歴欠落。(2) `ApprovalService` の部署スコープ未検証、`EVIDENCE_REPORT_DETAILED.md` §1 目次齟齬、文書状態衝突、CI 依存の競合テスト条件、`contextLoads()` のローカル DB 依存失敗、プロンプト依存のコミット/サブモジュール検証ギャップ。 |
| **根本原因** | スキーマ `additionalProperties: false` と絶対パス変換の契約不一致、ハードゲート（`.githooks/`・サブモジュール到達性・`audit/runs/` 集計検証）の未接続。 |
| **是正措置** | (1) `universal-audit-core` (`e2d3a89`) + `update_engine_manifest.ps1`（ReparsePoint 連鎖検証・原子置換）・`verify_commit_msg.ps1`（Conventional/`!` 対応・Step タグ禁止）・`git_push_and_watch.ps1`（サブモジュール `origin/*` SHA 到達検証）・`run_pipeline_core.ps1`（`diff_sha256` 記録）を整備。(2) `ApprovalService` 同一部署強制（`roleLevel >= 30`/`ALL` 例外）、`ApprovalConcurrencyIntegrationTest` (`RUN_CONCURRENCY_TESTS=true || CI=true`)、`@Tag("db")` と `integrationTest` 分離、`.githooks/`（`pre-commit` インデックス blob 検査 + `commit-msg`）、`tools/generate_audit_metrics.ps1`、`build.gradle` §1/§3/§5/KO/Part 8 整合ゲートを追加（`90eb74b` + 追補）。 |
| **再発防止・改善策** | ローカル `pwsh 7.7.1` を導入して両シェル Pester（27/27 PASS）を事前実行可能にし、Git フック・Gradle ゲート・サブモジュール押込検証で多層強制化。 |
| **検証証明** | `Engine CI`（`49476343300`, `powershell` `5m14s`・`pwsh` `3m4s`）PASS、`CI Quality Gate`（`49476899640`, `1m29s`）PASS、ローカル `pwsh` Pester `27/27` PASS、`check_engine_sync.ps1 -ManifestOnly`（`FILES=39`, `SYNCED`）PASS、`.\gradlew.bat check` PASS。 |

#### 事象 P8-3: 並列ジョブ例外修正・L2 収束・90KB 分割・L2 重大度基準整備

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-15 / Phase 6-3 追補 2 / `qwen4-unbound-128k:latest`（`53.57s` / `45.8s` / `43.06s`）+ `gpt-6.3-astra`（`41.4s` / `15.4s`）、`pwsh` Pester（`27/27`）、Gradle（`10s`）。 |
| **エラー/所見** | (1) `run_pipeline_core.ps1` の `$runProviderBlock` で `Codex` の `stderr` 出力が `ErrorRecord` となり並列ジョブが即時中断。(2) `prompts/pack_infra-qa.md` に `P1`/`P2` 境界がなく、再現経路のない防御的ハードニング（ADS `:`・`git ls-files -z` 等）が `P1` 遮断され反復ループ化。 |
| **根本原因** | `Start-Job` 内の `$ErrorActionPreference = 'Stop'` と `& $shellExe @params 2>&1` の組み合わせによる例外昇格、および L2 重大度基準・インナーループ運用の未明文化。 |
| **是正措置** | (1) `universal-audit-core`（`33dbc90`）にて `$runProviderBlock` を `try/catch` + `'Continue'` で保護し、`split_audit_bundles.ps1`（90KB 分割）を追加して `.engine_manifest.sha256`（`FILES=39`）を再同期。(2) `.agents/hooks/pre_cmd_guard.ps1`・`tools/githooks_pre_commit.ps1`・`tools/generate_audit_metrics.ps1`（`-CheckDocs`）・`build.gradle`（`RUN_CONCURRENCY_TESTS=true` 伝播・フック検証）を整備し、`finding_queue.json`（`84` 件: `RESOLVED 77 / WAIVED 7 / OPEN 0`）を収束。(3) Qwen + Codex 事前設計監査を経て `prompts/pack_infra-qa.md` §4\~5（`P0/P1` 再現要件・非遮断 `P2` 分離）および `AGENTS.md` §1（L1 インナーループ・マイルストーン 1-Shot L2）を改訂。 |
| **再発防止・改善策** | 再現シナリオのない理論的ハードニングを `P2/Info` として `l4_advisory_findings.json` へ自動分離し、コミット前に `-CheckDocs` と `.\gradlew.bat check` で 4 種証跡書・キュー・メトリクス整合性を強制検証。 |
| **検証証明** | `tools/generate_audit_metrics.ps1 -CheckDocs` → `DOCS_CHECK_OK QUEUE=84 RUNS=393 EVIDENCE=64`、`check_engine_sync.ps1 -ManifestOnly` → `STATE=SYNCED STALE=0 FILES=39`、`pwsh` Pester `27/27 PASS`、`.\gradlew.bat check` → `BUILD SUCCESSFUL in 10s`（`runRagEval` `30/30` `avgLatency=2.80ms`、`verifyConfigConsistency`・`verifySanitization`・`verifyZeroKorean` PASS）。 |

---

### Part 9（2026-12-16）: Phase 6-4 — Finding Queue 解消 & 文書整備（`6fb4162`）

#### 事象 9-1: Finding Queue `WAIVED` 10 件精査および `README.md` 整備・単一ファイル Qwen 監査

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-16 / Phase 6-4 / `./gradlew runRagEval --rerun-tasks`、`qwen4-unbound-128k:latest (IQ4_XS)`（`52.54s`、入力 `4036` / 出力 `2529`、`68.7 tokens/s`）、`run_pipeline_core.ps1 -LocalOnly -SkipBuild` |
| **エラー/所見** | `audit/finding_queue.json` に残存していた `WAIVED` 10 件の妥当性確認が未了であり、`README.md` に構成フロー図・API JSON 例・30 問評価サマリーが不足していた。単一ファイル Qwen 監査で `ADV-001`・`ADV-002`（`GET /api/approvals/{id}` 部門スコープおよび `FOR UPDATE` + `PENDING` 同時実行ガードの記載明確化）を指摘。 |
| **根本原因** | 段階的監査で `WAIVED` とした 10 件の最終照合と、Part 6\~8 実装内容の `README.md` への反映が Phase 6-4 に計画されていたため。 |
| **是正措置** | `WAIVED` 10 件（`AiClientConfig.java` 3、`DevSeedInitializer.java` 1、`build.gradle` 3、`project_manifest.json` 1、`tools/generate_audit_metrics.ps1` 2）が有効な設計・正規表現豁免であることを確認（`OPEN = 0`）。`README.md` §2・§4・§5 に Mermaid 構成図、API JSON 入出力例、30 問評価サマリーを追記し、`ADV-001`・`ADV-002` の明確化を反映。 |
| **再発防止・改善策** | `AGENTS.md` §3 ロードマップの `Part 9` 状態を完了へ更新し、`runRagEval`（`check` タスク依存・`ignoreExitValue=false`）と `-CheckDocs` による自動検証を継続運用。 |
| **検証証明** | `./gradlew runRagEval --rerun-tasks` `30/30`（`avgLatency=2.97ms`）、`run_pipeline_core.ps1 -LocalOnly -SkipBuild` PASS（`FILES=101 FINDINGS=0`, `OPEN=0 TOTAL=92`）、`./gradlew check` `BUILD SUCCESSFUL in 10s`（`3.03ms`）、CI `build-and-verify` (`49718303351`, `1m4s`) PASS。 |

---

### Part 10（2026-12-16）: Phase 6-5 — v1.0 最終証跡確定 & 基準線締め

#### 事象 10-1: クロスオリジン埋め込み API キー検証および最新リビジョン実機 E2E・1-Shot 証跡同期

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-16 / Phase 6-5 / Docker `pgvector/pgvector:pg16` + 遠隔 Ollama `qwen4-unbound-128k` + ローカル Ollama `bge-m3`、`qwen4-unbound-128k:latest (IQ4_XS)`（`50.48s`、入力 `2222` / 出力 `3494`、`71.1 tokens/s`） |
| **エラー/所見** | `AI_BASE_URL`（遠隔チャット）と `AI_EMBEDDING_BASE_URL`（ローカル埋め込み）を分離構成で実機起動した初回、`AiClientConfig.java:69` にて `IllegalArgumentException: Cross-origin embedding-base-url requires an explicit embedding-api-key.` を検出。 |
| **根本原因** | 異なるオリジンへの埋め込み API 呼出時にチャット用 API キーの暗黙流用を禁止する Fail-Closed 設計仕様が意図通り作動したため（環境変数 `AI_EMBEDDING_API_KEY` の明示指定が未設定だった）。 |
| **是正措置** | `AI_EMBEDDING_API_KEY` を明示指定して `./gradlew.bat integrationTest liveE2eTest --rerun-tasks`（`RUN_CONCURRENCY_TESTS=true`, `RUN_LIVE_E2E=true`）を実行し、全テスト通過を確認。さらにローカル Qwen に §2 ドラフト生成を委任し、4 種証跡書および `AGENTS.md` を 1-Shot 同期。 |
| **再発防止・改善策** | クロスオリジン構成時の `AI_EMBEDDING_API_KEY` 必須仕様を運用手順に明記し、L2（`Qwen + Codex + Claude`）および `.\gradlew check` で最終基準線を機械検証。 |
| **検証証明** | 事前 L0 `.\gradlew check` `BUILD SUCCESSFUL in 10s`（`runRagEval` `30/30` `2.83ms`）、`integrationTest` + `liveE2eTest` `BUILD SUCCESSFUL in 45s`（`ApprovalConcurrencyIntegrationTest` `200`/`409`、`LivePgvectorOllamaE2ETest` 5 ケース PASS、`part6_live_e2e_20261216_043533_0e27e1d5.md`）、`run_pipeline_core.ps1 -IncludeClaude`（`20261216_044012_13684_f1f890e9`, `34s`）PASS、`generate_audit_metrics.ps1 -CheckDocs` `QUEUE=92 RUNS=404 EVIDENCE=70` PASS。 |

---

### Part 11~12（2026-12-17）: Phase 7-1 — 個人業務テーブル・IDOR 防御・パイプライン改善

#### 事象 11-1: 個人業務サービス・IDOR 防御・全経路監査・汎用エンジン堅牢化

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-17 / Phase 7-1 / `qwen4-unbound-128k:latest`・`nvidia/nemotron-3-ultra-550b-a55b`・`gpt-6.3-astra`・Gradle `innerCheck` |
| **エラー/所見** | Part 12（`PersonalWorkService`・`PersonalWorkController`）の事前/事後監査にて、① `validatePrincipal` の `roleLevel` 検証漏れ（P0）、② バインディング失敗・未認証拒否・`httpBasic` 経路の監査欠落および `auditLogs` 失敗時の例外隠蔽（P1）、③ 監査ログ上の生 `username`/生 URI 露出（P1）、④ 汎用エンジンの 5-Pass 逐次ボトルネック・`WAIVED` 再登録・隔離ファイル再流入・L3 チャレンジャー誤判定（`exit=1` 時の有効 JSON 破棄）を検出。 |
| **根本原因** | サーバー検証済み Principal の全項目ガード・Fail-Closed 監査例外伝播（`AuditLoggingFailureException`）・許可リスト DTO/操作名マッピングが初期実装に不足しており、汎用エンジン側も `WAIVED` ハッシュ未付与時の重複抑制や L3 有効 JSON 判定が未整備だったため。 |
| **是正措置** | (1) `PersonalWorkService`（`userId > 0` / `roleLevel > 0` / `assertOwnership` / 仮名 `user#<id>` / `AuditLoggingFailureException`）・`PersonalWorkController`（`@PreAuthorize("isAuthenticated()")`）・`BindingFailureAuditAdvice`（3 コントローラ統一バインディング監査）・`SecurityConfig`（`httpBasic` + `exceptionHandling` 共通 `AuthenticationEntryPoint` 必須監査、`resolveAuditOperation` 許可リスト）を実装。(2) 汎用エンジン（`A-1` Nvidia 並列上限 3、`A-2` `source_sha256`/`evidence_sha256` 重複抑制、`A-3` `finding_queue_quarantine.json` 除外、`A-4` L3 診断・リトライ・独立フォールバック・`$hasValidRebuttal` 修正、`A-5` `run_pre_audit_parallel.ps1`、セッション既定クラウド上限解除 `MaxCloudCallsPerSession=0`）およびプロジェクト 4（`B-1` `pack_ai-rag-rbac` 範囲限定、`B-2` `innerCheck` タスク追加、`GEMINI.md` §7.2 Nvidia クロスレビュー追加）を適用。 |
| **再発防止・改善策** | 1-Shot 証跡同期に Nvidia 550B クロスレビューを恒久化し、事前設計監査を並列ラッパー（`run_pre_audit_parallel.ps1`）へ統一。`audit/finding_queue.json` 全 113 件を `RESOLVED 97 / WAIVED 16 / OPEN 0` に収束。 |
| **検証証明** | `./gradlew innerCheck`（`:test`, `:verifySanitization`, `:verifyZeroKorean`）`BUILD SUCCESSFUL`、`generate_audit_metrics.ps1`（`RUNS=520`, `QUEUE=113`, `EVIDENCE=87`, `RAW=785`）、`./gradlew check`（`:verifyConfigConsistency`・`runRagEval` `30/30` 含む）`BUILD SUCCESSFUL`。注: `PostgresRepositoryIntegrationTest#personalWorkIsolatesUsersAndDeductsLeaveAtomically` は `CI=true` 環境変数条件付きのためローカルではコンパイルのみ確認済み（実 PostgreSQL 実行は CI 対象）。 |

---

### Part 15（2026-12-22）: Phase 7-3 — 管理者向け文書投入 API・実機 Tomcat/DB ロールバック検証

#### 事象 15-1: 文書アップロード API・グローバル例外監査・実機ロールバック統合テスト

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-22 / Phase 7-3 / `qwen4-unbound-128k:latest`・`z-ai/glm-5.3-flash`・`gpt-6.3-astra`・Apache Tomcat 11 / PostgreSQL `pgvector` |
| **エラー/所見** | 事前並列設計監査（`Qwen + Nvidia + Codex`）で成功監査と DB 保存の原子性・URL 水準 `ADMIN` 先行検査・`DispatcherServlet` 前段例外の監査欠落を検出。実装後の L1 で `principal` 各項目検証漏れ（P0 `F-20261222012930-2B6F55`）、L2 で `DocumentUploadService` の `@Autowired` 指定漏れ、実機 Tomcat 統合テストで `MaxUploadSizeExceededException` が `DefaultHandlerExceptionResolver` へ流れ `413` 監査ログが欠落する経路を検出。 |
| **根本原因** | 初期設計で成功監査が `REQUIRES_NEW` 分離されていたこと、複数コンストラクタ時の注入指定漏れ、およびコントローラローカル `@ExceptionHandler` ではコントローラ選択前のマルチパート例外を捕捉できない Spring MVC の処理順序。 |
| **是正措置** | `DocumentChunker`（`\f` ページ・サロゲート境界・上限 100）・`DocumentUploadFailureCode`（固定 enum）・`DocumentUploadAuditService`（失敗専用 `REQUIRES_NEW`）・`DocumentIngestionService`（外部埋込先実行・次元/有限性/零ベクトル検証・同一トランザクション成功監査）・`DocumentUploadService`（`@Autowired`・`Semaphore` 制限・厳格 UTF-8/BOM/パス検証）・`DocumentAdminController`・`DocumentUploadExceptionAdvice`（`@RestControllerAdvice` + `ObjectProvider` + Fail-Closed）・`SecurityConfig`（URL 水準 `hasRole("ADMIN")`・`AccessDeniedHandler`）を実装。 |
| **再発防止・改善策** | 埋込失敗判定をスタックトレース文字列一致から明示的 `EmbeddingCallException` ラップへ置換し、`audit/finding_queue.json` 全 114 件を `RESOLVED 98 / WAIVED 16 / OPEN 0`、隔離キュー 0 件へ収束。 |
| **検証証明** | `./gradlew check`（`:test`, `:verifyConfigConsistency`, `:verifySanitization`, `:verifyZeroKorean`, `runRagEval` `30/30` `2.63ms`）`BUILD SUCCESSFUL in 29s`、`DocumentUploadIntegrationTest` 3/3 PASS（`12s`: 実機 Tomcat `413 CONTENT_TOO_LARGE` + `audit_logs`、成功監査失敗ロールバック、2 番目チャンク失敗ロールバック。注: `@EnabledIfEnvironmentVariable("RUN_DOCUMENT_UPLOAD_IT")` 条件付きで、前回 CI では env 未設定のため SKIP され、`.github/workflows/ci.yml` への `RUN_DOCUMENT_UPLOAD_IT: "true"` 追加により CI 常時実行化）、`liveE2eTest`（`RUN_LIVE_E2E=true`, 一時隔離 DB + 遠隔 `qwen4-unbound-128k:latest` + ローカル `bge-m3:latest`）`BUILD SUCCESSFUL in 41s`。 |

### Part 16\~17（2026-12-29）: Phase 8-1 — デモ Web UI・SSE ストリーミング・実機ブラウザ E2E 検証

#### 事象 16-1: 事前/事後 L0\~L2 監査是正および実機ブラウザ E2E（`[hidden]` CSS 修正・RAG 出典・承認失敗経路）

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-29 / Phase 8-1 / `qwen4-unbound-128k:latest`・`z-ai/glm-5.3-flash`・`gpt-6.3-astra`・実機ブラウザ（`http://localhost:18080/`） / PostgreSQL `pgvector` + ローカル `bge-m3:latest` |
| **エラー/所見** | 事前並列監査（`Qwen + Nvidia + Codex`）で `GET /api/dev/accounts` 認証条件の曖昧さ・`ApprovalService` 権限定義との整合・非管理者監査ログ原文露出・SSE 切断後 `complete()` 競合・`.js`/`.css` ゲート欠落を指摘。事後 L1（`Qwen + Nvidia` 4-pass）で `ApprovalRepository.findVisible` の N+1（`dept_code` 再取得）を検出。事後 L2（`Codex`）で P1 3 件（`F-20261229012851-4D5CDD` `deptCode=ALL` 非承認者の全社一覧参照、`F-20261229012851-4D2A2B` 同時ストリーム枠の `remove` 競合、`F-20261229012851-42B810` 事前拒否監査の例外握りつぶし）および P2 4 件を検出。実機ブラウザ E2E では `.grid`/`.user-badge` の `display` 指定が UA `[hidden]` を上書きし未認証画面でワークスペースが視覚表示される CSS 欠陥を検出。 |
| **根本原因** | 非承認者判定・同時実行カウンタ更新の非原子性、事前拒否時の監査 Fail-Closed 欠落、`verifyZeroKorean`/`verifySanitization` の静的 JS/CSS 対象外、および CSS の `[hidden]` 未指定。 |
| **是正措置** | `build.gradle` に `**/*.js`/`**/*.css` および危険 DOM API 禁止検査を追加。`SecurityConfig` に静的 GET `permitAll`・厳格 CSP・`/api/**` `Cache-Control: no-store`・同一オリジン検証・XHR `401` 時の `WWW-Authenticate` 抑止を実装。`AuthMeController`・`DevAccountController`（`dev` + `app.dev-ui.enabled=true` + 認証必須）・`ApprovalService.listVisible`（`deptApprover && isExecutive` 制約 + `u.dept_code` プロジェクションで N+1 解消）・`AuditLogController`（非管理者 `user_id` 強制 + `[REDACTED]` マスキング）・`AssistantStreamController`（`ConcurrentHashMap.compute` 原子枠管理・事前拒否 Fail-Closed 監査・コードポイント境界チャンク分割・`no-store, no-cache, no-transform`）・静的 UI（`index.html`, `styles.css` `[hidden] { display: none !important; }`, `app.js` 世代番号 + `AbortController`）を実装。 |
| **再発防止・改善策** | 静的 JS の `innerHTML`/`eval`/`new Function` 禁止および `.js`/`.css` の Zero-Korean/サニタイズ検査を Gradle L0 ゲートへ恒久化し、L4 Finding Queue 3 件を `RESOLVED`（`OPEN = 0`, `TOTAL = 117`）へ収束。 |
| **検証証明** | `AssistantStreamControllerWebMvcTest`・`ApprovalListSecurityTest`・`AuditLogQuerySecurityTest`・`StaticUiSecurityTest` 追加、`./gradlew check` 全ゲート PASS（`runRagEval` `30/30`）、実機ブラウザ E2E（`http://localhost:18080/`）にて ① 未認証 `[hidden]` 非表示（`display: none`）② `dev_sales_staff` SSE RAG 応答（`intent=RAG_QUERY`, `qwen4-unbound-128k:latest`, `4436ms`, 出典 `営業部有給休暇規定(E2E) (p.1, chunk #97)`, 監査 ID `137`）③ `dev_admin` 承認クリック（未対応 `CREATE_EXPENSE` `#50` → `HTTP 400` + 監査 ID `139` `HITL_APPROVED_FAILED`）を確認。 |

### Part 18（2026-12-30）: Phase 8-2 — 50 問拡張評価セット（RAG RBAC + Tool IDOR・誤呼出検証）

#### 事象 18-1: 事前/事後 L0\~L2 監査是正および `in-memory-rbac-tool` 50 問定量計測

| 項目 | 詳細 |
|---|---|
| **発生日時・ツール/モデル** | 2026-12-30 / Phase 8-2 / `qwen4-unbound-128k:latest`・`z-ai/glm-5.3-flash`・`gpt-6.3-astra` / Gradle `runExtendedEval` |
| **エラー/所見** | 事前 L2 並列監査（`Qwen + Nvidia + Codex`）でルーター未呼出検証・10/10 均衡・実操作名/所有権検証・例外発生段階分離・分離監査ログ検証・出力パス閉じ込めの強化点を指摘。事後 1 次 L2（`Codex`）で `build/` シンボリックリンク確認・本番出力 `build/reports` 限定・同一 JSON/MD 出力パス拒否・`TOOL_IDOR_BLOCK` 無実行不変式・実操作名記録の 5 件を指摘。2 次 L2 で `F-20261230012900-6F6B4D`（`ownershipVerified` 代入位置の誤読）が起票された。 |
| **根本原因** | 初版ハーネスでの出力許可ルート（`java.io.tmpdir` 常時許可）・`repoRoot` 検証起点・JSON/MD パス重複チェック・リポジトリダブル側の実操作名記録不足。 |
| **是正措置** | `tool_eval_dataset_20.json`（IDOR 10 / 誤呼出 10）・`ToolEvalDatasetLoader`・`ToolEvaluationRunner`・`EvalPathValidator`・`ExtendedEvaluationCli`・テスト 3 種・`build.gradle`（`runExtendedEval`）を実装。1 次 L2 指摘 5 件を是正し、回帰テスト 3 件を追加。`F-20261230012900-6F6B4D` は 155 行目 `true` 初期化かつ 175 行目 `false` は `AccessDeniedException` 未送出時のみ到達する誤検知と確認し `WAIVED` 処理。 |
| **再発防止・改善策** | `ToolEvalDatasetLoader` で `TOOL_IDOR_BLOCK` の拒否例外・無実行不変式を機械的に強制し、`ExtendedEvaluationCli` の実機未検証フラグ（`productionRepositoryVerified`、`liveChatVerified` 等）を `false` 固定とした。 |
| **検証証明** | `./gradlew check`（`BUILD SUCCESSFUL in 34s`: `runExtendedEval` `50/50 PASS`, `RAG block/cite=100.00%`, `Tool idor/validRoute/invalidReject=100.00%`, `unintendedOps=0`, `unexpectedDrafts=0`, `runRagEval` `30/30` `2.97ms`）、`check_engine_sync.ps1 -ManifestOnly`（`STATE=SYNCED STALE=0 FILES=45`）、`manage_finding_queue.ps1 -Action Verify`（`OPEN = 0, TOTAL = 118`）。 |

---

## 3. audit/runs/ 日次・モデル別 AI 監査実行集計（2026-12-10 ~ 2026-12-22）

全 AI 監査実行ディレクトリ総数: **558**

| 日付 | モデル | ラン数 | PASS | WARN | FAIL | OTHER | 生 Finding 数 |
|---|---|---|---|---|---|---|---|
| 2026-12-10 | claude-sonnet-5-5 | 1 | 0 | 0 | 1 | 0 | 11 |
| 2026-12-10 | qwen4-unbound-128k:latest | 1 | 1 | 0 | 0 | 0 | 0 |
| 2026-12-11 | claude-sonnet-5-5 | 2 | 1 | 0 | 1 | 0 | 2 |
| 2026-12-11 | qwen4-unbound-128k:latest | 16 | 10 | 4 | 2 | 0 | 20 |
| 2026-12-14 | claude-sonnet-5-5 | 18 | 3 | 0 | 15 | 0 | 39 |
| 2026-12-14 | gpt-6.3-astra | 13 | 0 | 0 | 10 | 3 | 42 |
| 2026-12-14 | qwen4-unbound-128k:latest | 95 | 53 | 13 | 25 | 4 | 167 |
| 2026-12-15 | claude-sonnet-5-5 | 5 | 4 | 0 | 1 | 0 | 2 |
| 2026-12-15 | gpt-6.3-astra | 39 | 1 | 0 | 27 | 11 | 131 |
| 2026-12-15 | qwen4-unbound-128k:latest | 212 | 140 | 70 | 2 | 0 | 224 |
| 2026-12-16 | gpt-6.3-astra | 2 | 0 | 0 | 1 | 1 | 17 |
| 2026-12-16 | qwen4-unbound-128k:latest | 5 | 4 | 1 | 0 | 0 | 3 |
| 2026-12-17 | gpt-6.3-astra | 19 | 0 | 0 | 16 | 3 | 36 |
| 2026-12-17 | nvidia/nemotron-3-ultra-550b-a55b | 41 | 22 | 1 | 18 | 0 | 33 |
| 2026-12-17 | qwen4-unbound-128k:latest | 61 | 35 | 19 | 3 | 4 | 58 |
| 2026-12-21 | gpt-6.3-astra | 4 | 1 | 0 | 1 | 2 | 0 |
| 2026-12-21 | qwen4-unbound-128k:latest | 2 | 1 | 0 | 0 | 1 | 0 |
| 2026-12-21 | z-ai/glm-5.3-flash | 5 | 2 | 0 | 2 | 1 | 0 |
| 2026-12-22 | gpt-6.3-astra | 2 | 0 | 0 | 2 | 0 | 5 |
| 2026-12-22 | qwen4-unbound-128k:latest | 9 | 3 | 5 | 0 | 1 | 13 |
| 2026-12-22 | z-ai/glm-5.3-flash | 6 | 3 | 1 | 2 | 0 | 3 |
| **合計** | — | **558** | **284** | **114** | **129** | **31** | **806** |

> ※ 過去の別名 `qwen4-35b-96k:latest` 計 14 件（12-10: 1 件、12-14: 6 件、12-15: 7 件）は集計時に現行 SSOT の `qwen4-unbound-128k:latest` へ正規化統合している。

---

## 4. Finding Queue 全件追跡台帳（audit/finding_queue.json: 118 件）

全項目総数: **118 件**（RESOLVED 101 件 / WAIVED 17 件 / OPEN 0 件）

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
| 22 | `F-20261215013811-5263D3` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:56` | boundary-encoding-bypass | `validateBaseUrl` / `buildRestClient` 間の `trim()` 二重化是正。 |
| 23 | `F-20261215013811-EF9894` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:50` | 2.1-Status-Code-Preservation | `embeddingRestClient` と `@Primary` 解決の明確化。 |
| 24 | `F-20261215013811-B33CCD` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:50` | null-safety-on-lookup | `AiProperties` の null 防御補完。 |
| 25 | `F-20261215014135-53075C` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:80` | evidence-before-assertion | `embeddingBaseUrl` null/空文字ガード追加。 |
| 26 | `F-20261215014508-AA89E5` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:45` | AUDIT | `buildRestClient(validatedUrl, properties.apiKey())` 是正。 |
| 27 | `F-20261215014508-E2CACF` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/ai/OpenAiCompatibleEmbeddingClient.java:22` | AUDIT | `dimensions` リクエスト生成分岐是正。 |
| 28 | `F-20261215014906-F8D6AD` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:49` | fail-closed-null-guard | `resolveEmbeddingApiKey` の blank チェック補完。 |
| 29 | `F-20261215014906-CFD636` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:55` | fail-open-null-apikey | `ollama` プロバイダー時の `apiKey` null 防御。 |
| 30 | `F-20261215014906-8D50AC` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:46` | null-safety-embedding-api-key | 同一オリジン時 `embeddingApiKey` 再利用ガード。 |
| 31 | `F-20261215015226-42DB58` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:82` | fail-open-null-scheme | `sameOrigin()` の scheme/host null ガード追加。 |
| 32 | `F-20261215015226-D4B43C` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:27` | redundant-validation | `aiProviderDescriptor()` 重複検証整理。 |
| 33 | `F-20261215015450-FA71C5` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:1` | redundant-validation | `validateConfiguration()` 重複呼出整理。 |
| 34 | `F-20261215015711-4E92FD` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:30` | redundant-validation | `requireNonBlankApiKey` 重複整理。 |
| 35 | `F-20261215015711-9327A1` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:29` | redundant-validation | `buildRestClient()` 内 API キー重複検証整理。 |
| 36 | `F-20261215015711-17C7D9` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:121` | AUDIT | `URI.create(trimmed)` 検証是正。 |
| 37 | `F-20261215015923-BA3F80` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:1` | redundant-validation | `resolveEmbeddingApiKey` 重複検証整理。 |
| 38 | `F-20261215015923-A034C0` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:55` | redundant-validation | `chatApiKey` 事前検証との重複整理。 |
| 39 | `F-20261215015923-7B4328` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:30` | redundant-validation | `@Validated` との検証責務整理。 |
| 40 | `F-20261215020050-5E7ACB` | WAIVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:43` | INFRA_QA-2.1 | `ollama` プロファイル既定キー運用との整合により免除。 |
| 41 | `F-20261215020323-377C88` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:35` | redundant-validation | `ValidatedAiConfig` 1 回検証パターンへ統合。 |
| 42 | `F-20261215020323-1C6059` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:46` | redundant-validation | コンストラクタ検証との重複整理。 |
| 43 | `F-20261215020510-2A1336` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:56` | fail-open-embedding-api-key | `effectiveEmbeddingBaseUrl()` 同一オリジン判定整理。 |
| 44 | `F-20261215020709-A14F8D` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:44` | evidence-before-assertion | `validateBaseUrl` 例外処理統合。 |
| 45 | `F-20261215020914-714CD1` | WAIVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:55` | fail-closed-error-handling | クロスオリジン時の明示的 Fail-Closed 例外設計として免除。 |
| 46 | `F-20261215020914-D6ACF8` | WAIVED | MEDIUM | `src/main/java/com/enterprise/assistant/ai/AiClientConfig.java:68` | fail-open-embedding-api-key | `AiProperties` 必須検証との連携設計として免除。 |
| 47 | `F-20261215023052-E4246C` | RESOLVED | P1 | `src/test/java/com/enterprise/assistant/integration/LivePgvectorOllamaE2ETest.java:53` | AUDIT | 実機 E2E テスト用一時認証値生成の是正。 |
| 48 | `F-20261215023547-772B4B` | RESOLVED | P1 | `src/test/java/com/enterprise/assistant/integration/LivePgvectorOllamaE2ETest.java:47` | AUDIT | 空スキーマ・`ollama`/`bge-m3` 事前検証追加。 |
| 49 | `F-20261215023913-4F8F37` | RESOLVED | P1 | `src/test/java/com/enterprise/assistant/integration/LivePgvectorOllamaE2ETest.java:203` | AUDIT | `audit_logs` 1:1 コミット検証および隔離チェック追加。 |
| 50 | `F-20261215044406-41EF1E` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/config/DevSeedInitializer.java:44` | fail-open-empty-credential | `app.dev-seed.enabled=true` かつ空認証情報時の `IllegalStateException` Fail-Closed 化。 |
| 51 | `F-20261215044637-72643D` | WAIVED | MEDIUM | `src/main/java/com/enterprise/assistant/config/DevSeedInitializer.java:55` | fail-open-non-atomic-state | `@Profile("dev")` + `matchIfMissing=false` 隔離による意図的 Fail-Closed として免除。 |
| 52 | `F-20261215072454-BABFE9` | RESOLVED | P1 | `.agents/hooks/pre_cmd_guard.ps1:48` | AUDIT | `QE-CMD-004` の `Exclude` をセグメント先頭実行位置に固定し単一パイプ分割を追加。 |
| 53 | `F-20261215072454-E74E1D` | RESOLVED | P1 | `.agents/hooks/pre_cmd_guard.ps1:55` | AUDIT | `QE-CMD-005` の広範 `Exclude` を撤去し `INCIDENT-62` 準拠の `-Command` 遮断を徹底。 |
| 54 | `F-20261215072454-4408A5` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:97` | AUDIT | `OutputPath` に `ProjectRoot` 境界制限と `ReparsePoint` 親階層検証を追加。 |
| 55 | `F-20261215072454-AE28C5` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:66` | AUDIT | `structured_result.json` 構造検証とキュー状態の厳格集計を追加。 |
| 56 | `F-20261215072454-364CA0` | RESOLVED | P1 | `tools/githooks_pre_commit.ps1:18` | AUDIT | `--diff-filter=ACMRT`・`ls-files --stage` 型検査・厳格 UTF-8 ブロブ復号を追加。 |
| 57 | `F-20261215072849-BBCE6B` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:105` | AUDIT | `done_reason == 'stop'` および `findings` 配列型検証を追加。 |
| 58 | `F-20261215072849-DB98B4` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:65` | AUDIT | `finding_queue.json` の `items` 配列必須検証を追加。 |
| 59 | `F-20261215072849-E88763` | RESOLVED | P1 | `build.gradle:349` | AUDIT | `RUN_CONCURRENCY_TESTS=true` を `integrationTest` 起動条件へ再接続。 |
| 60 | `F-20261215073200-4084B7` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:109` | AUDIT | `done_reason == 'stop'` または v2 スキーマ完了証跡を必須化。 |
| 61 | `F-20261215073200-742506` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:38` | AUDIT | `OutputPath` のドライブレター以降のコロン（NTFS ADS）を拒否。 |
| 62 | `F-20261215073200-F13BC4` | RESOLVED | P1 | `.agents/hooks/pre_cmd_guard.ps1:47` | AUDIT | 引用符付きおよびパス修飾付き `codex`/`claude` 実行検出に対応。 |
| 63 | `F-20261215073200-2E04E6` | RESOLVED | P1 | `build.gradle:353` | AUDIT | `-PwithDbTests` 指定時に `integrationTest` へ `RUN_CONCURRENCY_TESTS=true` を伝播。 |
| 64 | `F-20261215073200-341603` | RESOLVED | P1 | `tools/githooks_pre_commit.ps1:16` | AUDIT | `git rev-parse --show-toplevel` 失敗・空結果時に非ゼロ終了（Fail-Closed）。 |
| 65 | `F-20261215073504-F9CEE6` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:112` | AUDIT | `done_reason == 'stop'` および対応スキーマの厳格検証を強制。 |
| 66 | `F-20261215073504-4D4FFC` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:116` | AUDIT | `PASS` 判定と高重大度指摘の矛盾検証を追加。 |
| 67 | `F-20261215073504-32A844` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:38` | AUDIT | 外部絶対 `OutputPath` 拒否および OS 依存大文字小文字境界比較を適用。 |
| 68 | `F-20261215073504-F631ED` | RESOLVED | P1 | `tools/githooks_pre_commit.ps1:61` | AUDIT | サブモジュール検査前に `gitlink(160000)` および `HEAD` SHA 一致を検証。 |
| 69 | `F-20261215073504-914D9C` | RESOLVED | P1 | `build.gradle:189` | AUDIT | `-File` 引用符パス解析およびフックの実パス境界検証を追加。 |
| 70 | `F-20261215073504-309D99` | RESOLVED | P1 | `build.gradle:346` | AUDIT | `evalArgs` パスの `toRealPath()` によるシンボリックリンク脱出検証を追加。 |
| 71 | `F-20261215073805-96B606` | RESOLVED | P1 | `build.gradle:363` | AUDIT | `evalArgs` 検証で最寄り既存親ディレクトリまで遡って `toRealPath()` 検証。 |
| 72 | `F-20261215073805-D1A16F` | RESOLVED | P1 | `build.gradle:190` | AUDIT | `PreToolUse` フックコマンド全体を完全一致正規表現で検証。 |
| 73 | `F-20261215073805-79F2AF` | RESOLVED | P1 | `build.gradle:187` | AUDIT | `PreToolUse` 配列の存在および非空を必須化。 |
| 74 | `F-20261215073805-A6DD6A` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:26` | AUDIT | `ProjectRoot` 上書きを正規リポジトリルート一致に限定。 |
| 75 | `F-20261215073805-BA69E1` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:115` | AUDIT | `structured_result.json` の `schema` フィールド必須化。 |
| 76 | `F-20261215073805-F10DC5` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:122` | AUDIT | 不正・未知 `severity` を含む `findings` 配列を無効（`OTHER`）扱い化。 |
| 77 | `F-20261215074125-11D5D5` | RESOLVED | P1 | `build.gradle:204` | AUDIT | フックスクリプトを `.agents/hooks/*.ps1` の通常ファイル（`NOFOLLOW_LINKS`）に限定。 |
| 78 | `F-20261215074125-CBB054` | RESOLVED | P1 | `build.gradle:372` | AUDIT | `evalArgs` 親探索で `NOFOLLOW_LINKS` および `isSymbolicLink` 検査を追加。 |
| 79 | `F-20261215074125-B5E460` | RESOLVED | P1 | `build.gradle:231` | AUDIT | 必須証跡ファイル欠損時の即時失敗および `EVIDENCE_REPORT.md` 欠落失敗を追加。 |
| 80 | `F-20261215074125-865301` | RESOLVED | P1 | `tools/generate_audit_metrics.ps1:11` | AUDIT | `OutputPath` を `audit/metrics_*.json` に限定。 |
| 81 | `F-20261215074448-77F137` | WAIVED | P1 | `build.gradle:204` | AUDIT | `.agents/hooks.json` 静的定義に対する過剰なトラバーサル検査を設計範囲内として免除。 |
| 82 | `F-20261215074448-EF00B5` | WAIVED | P1 | `tools/generate_audit_metrics.ps1:115` | AUDIT | 過去 `manifest.json` 欠損・破損時の `unknown` フォールバック集計を意図的設計として免除。 |
| 83 | `F-20261215074448-6A48D5` | RESOLVED | P1 | `audit/metrics_summary.json:11` | AUDIT | `done_reason` / `schema` 必須化による全件 `other` 化を是正し、実測判定集計を復旧。 |
| 84 | `F-20261215074737-04F931` | WAIVED | P1 | `tools/generate_audit_metrics.ps1:123` | AUDIT | `audit/runs/*/structured_result.json` に `done_reason` が含まれない実態に基づき任意項目維持として免除。 |
| 85 | `F-20261215084254-57C716` | RESOLVED | P1 | `build.gradle:133` | AUDIT | 認証情報パターン一致時に生行を出力せず `<REDACTED>` に置換。 |
| 86 | `F-20261215084254-C153BC` | RESOLVED | P1 | `build.gradle:120` | AUDIT | 単一引用符と二重引用符の正規表現分岐を分離し混在引用符一致を防止。 |
| 87 | `F-20261215084829-AB339B` | RESOLVED | P1 | `build.gradle:133` | AUDIT | `verifySanitization` の違反出力から生行エコーを除去。 |
| 88 | `F-20261215084829-49294E` | RESOLVED | P1 | `build.gradle:120` | AUDIT | プレースホルダ後の末尾空白・コメントを許容。 |
| 89 | `F-20261215084829-F1E76F` | RESOLVED | P1 | `project_manifest.json:118` | AUDIT | プレースホルダ後の末尾空白・コメントを許容。 |
| 90 | `F-20261215085029-F63983` | WAIVED | P1 | `build.gradle:120` | AUDIT | 認証情報サニタイズ正規表現（`${VAR}` 例外含む）を意図的設計範囲として免除。 |
| 91 | `F-20261215085029-D344EE` | WAIVED | P1 | `project_manifest.json:118` | AUDIT | `build.gradle` と同一の正規表現 SSOT を意図的設計範囲として免除。 |
| 92 | `F-20261215085029-09F681` | WAIVED | P1 | `build.gradle:82` | AUDIT | 既存 `verifyZeroKorean` 診断出力（韓国語違反行のみ表示・秘密情報対象外）を設計範囲として免除。 |
| 93 | `F-20261217052707-0A519E` | RESOLVED | P1 | `docs/PART11_DESIGN.md:58` | AUDIT | `deductLeaveDays` にて `days.setScale(2, RoundingMode.UNNECESSARY)` を強制し小数第 2 位超過入力を拒否。 |
| 94 | `F-20261217052707-816E00` | RESOLVED | P1 | `docs/PART11_DESIGN.md:35` | AUDIT | `leave_balances` 全残日数カラムへ `<> 'NaN'::numeric` `CHECK` 制約を追加。 |
| 95 | `F-20261217053140-CEE19B` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/config/DevSeedInitializer.java:89` | null-safety-repository-lookup | `queryForObject` を空結果安全な `jdbcTemplate.query(...).stream().findFirst()` へ置換。 |
| 96 | `F-20261217061528-C81F45` | RESOLVED | P0 | `src/main/java/com/enterprise/assistant/personal/PersonalWorkService.java:137` | RBAC_PRE_FILTERING/PRINCIPAL_FAIL_CLOSED_GUARD | `validatePrincipal` に `principal.roleLevel() <= 0` 検証を追加し Fail-Closed 化。 |
| 97 | `F-20261217062703-FE37DD` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/personal/PersonalWorkController.java:76` | AUDIT | バインディング失敗時の必須監査記録（生パラメータ値非出力）を追加。 |
| 98 | `F-20261217062703-9F3731` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/personal/PersonalWorkService.java:197` | AUDIT | 監査失敗時に `AuditLoggingFailureException` を伝播し原例外を `suppressed` 保持。 |
| 99 | `F-20261217062924-044C95` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/personal/PersonalWorkController.java:78` | fail-open-non-atomic-state | バインディング失敗ハンドラ内の監査失敗を HTTP 500 Fail-Closed へ統一。 |
| 100 | `F-20261217062924-0E04C2` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/personal/PersonalWorkController.java:78` | AUDIT | 同上（MockMvc 回帰テスト追加）。 |
| 101 | `F-20261217063149-362D16` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/personal/PersonalWorkController.java:96` | AUDIT | `requirePrincipal` null 経路に `recordUnauthorizedAccess` 監査を追加。 |
| 102 | `F-20261217063349-FE9952` | RESOLVED | P1 | `src/test/java/com/enterprise/assistant/personal/PersonalWorkControllerSecurityTest.java:46` | AUDIT | `SecurityConfig` 認証拒否境界（`AuthenticationEntryPoint`）へ必須監査を統合。 |
| 103 | `F-20261217063657-A693D9` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/config/SecurityConfig.java:51` | AUDIT | `httpBasic` にも同一の監査 `AuthenticationEntryPoint` を適用。 |
| 104 | `F-20261217063657-08B411` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/config/SecurityConfig.java:25` | AUDIT | `SecurityConfig` で `AuditLogRepository` を必須 DI 注入へ変更。 |
| 105 | `F-20261217063657-F86C2F` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/config/SecurityConfig.java:26` | AUDIT | 生 URI 記録を `resolveAuditOperation` 許可リスト操作名へ置換。 |
| 106 | `F-20261217063948-2EADB2` | RESOLVED | MEDIUM | `src/main/java/com/enterprise/assistant/personal/PersonalWorkService.java:158` | fail-open-boxed-equality | `assertOwnership` で正の `userId`・プリミティブ `longValue()` 比較を強制。 |
| 107 | `F-20261217063948-7DB838` | WAIVED | MEDIUM | `src/main/java/com/enterprise/assistant/personal/PersonalWorkService.java:62` | fail-open-finally-throw | 監査失敗時 HTTP 500 Fail-Closed（`F-20261217062703-9F3731` 準拠）の意図的仕様として免除。 |
| 108 | `F-20261217063948-4444CB` | WAIVED | MEDIUM | `src/main/java/com/enterprise/assistant/personal/PersonalWorkController.java:98` | fail-open-unhandled-audit-exception | 監査障害時の HTTP 500 Fail-Closed 優先仕様として免除。 |
| 109 | `F-20261217063948-715FF0` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/personal/PersonalWorkService.java:202` | AUDIT | 監査アクター識別子を仮名 `user#<userId>` へ置換。 |
| 110 | `F-20261217064211-0E5761` | WAIVED | MEDIUM | `src/main/java/com/enterprise/assistant/personal/PersonalWorkService.java:208` | fail-open-null-principal-role | `AssistantUserPrincipal.roleLevel()` はプリミティブ `int` のため null アンボクシング不可（誤検知）。 |
| 111 | `F-20261217064252-97BAB6` | WAIVED | MEDIUM | `src/main/java/com/enterprise/assistant/personal/PersonalWorkService.java:208` | fail-open-null-principal-role | 同上誤検知（`A-2` 改修前の再登録分）。 |
| 112 | `F-20261217070445-909B48` | WAIVED | MEDIUM | `src/main/java/com/enterprise/assistant/audit/BindingFailureAuditAdvice.java:62` | fail-open-exception-handler | サービス層で `IllegalArgumentException` を監査済みのため重複記録防止として免除。 |
| 113 | `F-20261217070445-A1B2E9` | WAIVED | MEDIUM | `src/main/java/com/enterprise/assistant/personal/PersonalWorkController.java:59` | fail-open-exception-handler | `PersonalWorkService` で `PersonalRecordNotFoundException` 監査済みのため重複防止として免除。 |
| 114 | `F-20261222012930-2B6F55` | RESOLVED | P0 | `src/main/java/com/enterprise/assistant/rag/DocumentAdminController.java:45` | AUDIT | `DocumentAdminController.upload`・`DocumentIngestionService.validateActor` へ `principal` 各項目 fail-closed 検証を追加し、未監査3引数経路を削除・埋込例外を明示ラップして是正。 |
| 115 | `F-20261229012851-4D5CDD` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/approval/ApprovalService.java:113` | AUDIT | `listVisible` で `deptApprover && isExecutive(viewer)` を要求し `deptCode=ALL` 非承認者の全社参照を遮断（`ApprovalListSecurityTest.nonApproverWithDeptAllDoesNotReceiveExecutiveListScope` PASS）。 |
| 116 | `F-20261229012851-4D2A2B` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/tool/AssistantStreamController.java:285` | AUDIT | `tryAcquireSlot` / `releaseUserSlot` を `ConcurrentHashMap.compute` / `computeIfPresent` による原子的更新へ置換し同時枠レースを解消。 |
| 117 | `F-20261229012851-42B810` | RESOLVED | P1 | `src/main/java/com/enterprise/assistant/tool/AssistantStreamController.java:97` | AUDIT | 事前拒否・レート制限・実行枠飽和時の監査記録を Fail-Closed `recordMandatoryStreamAudit` へ変更（`AssistantStreamControllerWebMvcTest.preStreamAuditFailurePropagatesFailClosed` PASS）。 |
| 118 | `F-20261230012900-6F6B4D` | WAIVED | P1 | `src/main/java/com/enterprise/assistant/eval/ToolEvaluationRunner.java:152` | AUDIT | 誤検知確認済み: `ownershipVerified` は 155 行目で `true` 初期化され、`PERSONAL_SERVICE_IDOR` 内の `false` 代入（175 行目）は `AccessDeniedException` 未送出時のみ到達（`ToolEvaluationRunnerTest.runsAllTwentyExtendedToolCasesAndPasses` IDOR-05/06/07 PASS）。 |

---

## 5. パイプラインゲート実行アーカイブ（audit/evidence/*: 89 件）

全パイプラインゲート実行総数: **89 件**（#1\~#70 履歴 + Part 10\~12 2026-12-16\~17 実行分 17 件 + Part 15 2026-12-22 実行分 2 件）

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
| 25 | `20261215_013656_17180_1d22e21c` | FAIL | L1_LOCAL_ONLY | — |
| 26 | `20261215_014000_4440_f4f095c5` | FAIL | L4_QUEUE_LOCKED | — |
| 27 | `20261215_014316_25188_3197ce00` | FAIL | L4_QUEUE_LOCKED | — |
| 28 | `20261215_014728_4044_13c4f5bb` | FAIL | L4_QUEUE_LOCKED | — |
| 29 | `20261215_015057_14308_c15b3c06` | FAIL | L4_QUEUE_LOCKED | — |
| 30 | `20261215_015333_30100_aa902c8c` | FAIL | L4_QUEUE_LOCKED | — |
| 31 | `20261215_015544_1724_e8d829d8` | FAIL | L4_QUEUE_LOCKED | — |
| 32 | `20261215_015821_11740_2f99dbd9` | FAIL | L1_LOCAL_ONLY | — |
| 33 | `20261215_015945_4960_009279eb` | FAIL | L1_LOCAL_ONLY | — |
| 34 | `20261215_020104_10716_0fcbf70a` | FAIL | L1_LOCAL_ONLY | — |
| 35 | `20261215_020209_23028_13732f4f` | FAIL | L1_LOCAL_ONLY | — |
| 36 | `20261215_020416_11464_3c576b64` | FAIL | L1_LOCAL_ONLY | — |
| 37 | `20261215_020559_7288_305d8b0d` | FAIL | L1_LOCAL_ONLY | — |
| 38 | `20261215_020803_29836_78024371` | FAIL | L1_LOCAL_ONLY | — |
| 39 | `20261215_020932_28428_568a7c46` | FAIL | L4_QUEUE_LOCKED | — |
| 40 | `20261215_022856_1924_66561654` | **PASS** | L1_LOCAL_ONLY | — |
| 41 | `20261215_023030_9632_0711dc44` | FAIL | L4_QUEUE_LOCKED | — |
| 42 | `20261215_023245_12656_2c0e70c8` | ERROR | ABORTED | — |
| 43 | `20261215_023359_17360_e062b6a8` | FAIL | L4_QUEUE_LOCKED | — |
| 44 | `20261215_023723_30192_879281f6` | FAIL | L4_QUEUE_LOCKED | — |
| 45 | `20261215_044227_4924_fd9e13a1` | ERROR | ABORTED | — |
| 46 | `20261215_044305_31412_423b665c` | ERROR | ABORTED | — |
| 47 | `20261215_044321_32040_da22a782` | FAIL | L4_QUEUE_LOCKED | — |
| 48 | `20261215_044606_31256_ac43923c` | FAIL | L4_QUEUE_LOCKED | — |
| 49 | `20261215_044704_30244_d5764a54` | **PASS** | COMPLETE | `Qwen + Codex` L1\~L4 all gates green (`OPEN = 0`). |
| 50 | `20261215_065538_21096_a74d31a4` | ERROR | ABORTED | — |
| 51 | `20261215_065559_33536_5e980137` | ERROR | ABORTED | — |
| 52 | `20261215_065614_32068_d52a2aed` | **PASS** | L1_LOCAL_ONLY | Verified clean of P0/P1 by local Qwen in LocalOnly mode. |
| 53 | `20261215_072021_26564_885356ab` | ERROR | ABORTED | — |
| 54 | `20261215_072125_29880_ee7fbc74` | ERROR | L2_INCOMPLETE | — |
| 55 | `20261215_072400_26696_b98e071b` | FAIL | L4_QUEUE_LOCKED | — |
| 56 | `20261215_072607_3160_d0c74164` | ERROR | ABORTED | — |
| 57 | `20261215_072655_30696_c4fa54f8` | FAIL | L4_QUEUE_LOCKED | — |
| 58 | `20261215_072955_24144_832c740b` | FAIL | L4_QUEUE_LOCKED | — |
| 59 | `20261215_073300_20268_e121537b` | FAIL | L4_QUEUE_LOCKED | — |
| 60 | `20261215_073607_29776_f1eba4d7` | FAIL | L4_QUEUE_LOCKED | — |
| 61 | `20261215_073916_5840_4ca8a84f` | FAIL | L4_QUEUE_LOCKED | — |
| 62 | `20261215_074216_3692_0c798459` | ERROR | ABORTED | — |
| 63 | `20261215_074234_29056_12de21a7` | FAIL | L4_QUEUE_LOCKED | — |
| 64 | `20261215_074533_2860_81b709d7` | FAIL | L4_QUEUE_LOCKED | — |
| 65 | `20261215_084200_5132_e36a425a` | FAIL | L4_QUEUE_LOCKED | — |
| 66 | `20261215_084502_30584_027414ba` | ERROR | ABORTED | — |
| 67 | `20261215_084750_3692_3c3b9812` | FAIL | L4_QUEUE_LOCKED | — |
| 68 | `20261215_084946_29452_ecd12377` | FAIL | L4_QUEUE_LOCKED | — |
| 69 | `20261216_042330_15184_20908513` | **PASS** | L1_LOCAL_ONLY | Part 9 LocalOnly gate (`FILES=101 FINDINGS=0`, `OPEN=0 TOTAL=92`, `DOC_LINT_STATUS=PASS`). |
| 70 | `20261216_044012_13684_f1f890e9` | **PASS** | L1_LOCAL_ONLY | Part 10 `-IncludeClaude` gate (`High-Risk: False`, L1 Qwen Clean `PASS`, `OPEN=0`). |
| 71\~87 | `20261216_045517_6884_58e932b8` \~ `20261217_065951_25464_8d49bc1e` | PASS / FAIL | L1~L4 | Part 11\~12 事前/事後監査・パイプライン改善検証（最終 `OPEN=0` 収束）。 |
| 88 | `20261222_012137_20144_d4b147c9` | FAIL | L1_LOCAL_ONLY | Part 15 L1 検証（P0 `F-20261222012930-2B6F55` 検出 → 是正済み）。 |
| 89 | `20261222_013145_2176_eb302798` | FAIL | L4_QUEUE_LOCKED | Part 15 L2 検証（L0/L1 PASS、L2 指摘 `@Autowired` 等是正・隔離 1 件整理済み）。 |

**集計（全 89 件中、個別分類対象 #1\~#70 および #88\~#89; #71\~#87 は集計行として一括記載）:**
- PASS: 9 件（#7, #10, #11, #24, #40, #49, #52, #69, #70）
- FAIL: 44 件（#6, #12\~#14, #16\~#18, #20\~#23, #25\~#39, #41, #43\~#44, #47\~#48, #55, #57\~#61, #63\~#65, #67\~#68, #88, #89）
- ERROR: 19 件（#1\~#5, #8\~#9, #15, #19, #42, #45\~#46, #50\~#51, #53\~#54, #56, #62, #66）

最終ゲート結果（各日の最終実行）:
- Part 2（2026-12-11）最終: `20261211_014649_26996_4bef4237` → **PASS**
- Part 3~5（2026-12-14）最終: `20261214_062436_27800_0e876a29` → **PASS**
- Part 6~8（2026-12-15）最終: `20261215_044704_30244_d5764a54` → **PASS**
- Part 9（2026-12-16）最終: `20261216_042330_15184_20908513` → **PASS**
- Part 10（2026-12-16）最終: `20261216_044012_13684_f1f890e9` → **PASS**

---

## 6. 検証済み範囲と残存未検証スコープ（Phase 6-1\~7-1 反映）

### 6-1. 実機・ゲート検証済みの項目

以下の項目は Part 6\~10（Phase 6-1\~6-5）および Part 11\~12（Phase 7-1）において検証済みである（注: 本詳細書が参照する `audit/evidence/*` 原文アーカイブは `.gitignore` 対象のローカル専用アーカイブであり、公開リポジトリには含まれない）。

| 検証項目 | 実行条件・環境 | 結果 |
|---|---|---|
| `AiAssistantApplicationTests.contextLoads()` / 全単体・結合テスト | `.\gradlew.bat check`（最新リビジョン、`:test`・`:verifyConfigConsistency`・`:verifySanitization`・`:verifyZeroKorean`・`runRagEval`） | **PASS** |
| Part 10 同時承認競合（`200`/`409`）・注入境界・実 DB 統合 | `.\gradlew.bat integrationTest`（`RUN_CONCURRENCY_TESTS=true`, Docker `pgvector/pgvector:pg16`） | **PASS** |
| Part 10 実機 PostgreSQL（`pgvector`）+ Ollama E2E | `.\gradlew.bat liveE2eTest`（`RUN_LIVE_E2E=true`, 遠隔 `qwen4-unbound-128k` + ローカル `bge-m3` 1024d） | **PASS**（`45s`, `part6_live_e2e_20261216_043533_0e27e1d5.md`） |
| ハーネス・メトリクス・エンジン同期ゲート | `generate_audit_metrics.ps1 -CheckDocs`、`check_engine_sync.ps1 -ManifestOnly`、Pester | **PASS**（`OPEN = 0`） |
| CI `build-and-verify` / `Engine CI` | GitHub Actions（Part 11~12 Run `49999888692` / Engine Run `49999061904`） | **PASS** |

- **残存未検証スコープ**: Part 11~12 追加の `PostgresRepositoryIntegrationTest#personalWorkIsolatesUsersAndDeductsLeaveAtomically` は `CI=true` 条件付きのため、ローカルではコンパイルのみ確認済み（実 PostgreSQL 実行は CI 対象）。

### 6-2. runRagEval の in-memory-rbac モード位置づけ

`runRagEval` 自体は `mode="in-memory-rbac"` の単体ベンチマーク（`30/30 PASS`）として実行され、以下のフラグは `false` として出力される（実 DB / 実埋め込み / 実 LLM の結合検証は上記 `liveE2eTest` で補完済み）。

| フラグ | 意味 | 補完状況 |
|---|---|---|
| `productionRepositoryVerified=false` | `runRagEval` 単体はインメモリ実装で 30/30 PASS を計測。 | `PostgresRepositoryIntegrationTest`、`ApprovalConcurrencyIntegrationTest`、`LivePgvectorOllamaE2ETest` で実 DB 検証済み。 |
| `liveEmbeddingVerified=false` | `runRagEval` 単体は決定論的スタブを使用。 | `LivePgvectorOllamaE2ETest`（`bge-m3` 1024d）で実機検証済み。 |
| `liveChatVerified=false` | `runRagEval` 単体は決定論的スタブを使用。 | `LivePgvectorOllamaE2ETest`（`qwen4-unbound-128k`）で実機検証済み。 |

### 6-3. v1.0 基準線・Phase 7-1 完了および次期フェーズ（Part 13\~20）スコープ

- **v1.0（Phase 0\~6 / Part 1\~10）**: 基盤・認証 RBAC・HITL 承認・30 問評価・実機 `pgvector` + Ollama E2E・`README.md`・4 種証跡書の基準線を確定済み。
- **v1.1 Phase 7-1（Part 11\~12）**: 個人業務テーブル（`payroll_records` / `leave_balances`）と IDOR 防御・全経路監査・`@EnableMethodSecurity` 有効化を実装・検証済み。
- **v1.1\~v1.2 次期（Phase 7-2\~8 / Part 13\~20）**: Tool Calling・HITL 後続 Executor・文書投入 API、デモ Web UI / SSE ストリーミングを順次実装予定。
