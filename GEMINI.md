# Enterprise RBAC AI Assistant 品質検証パイプライン 運用規約 v1.0 (Core Constitution)

施行日: 2026-12-10  
適用対象: 社内権限ベースAI業務アシスタント（Spring Boot 4.2 + PostgreSQL `pgvector` + Ollama）の実装および5層ハイブリッドAI検証システム

---

## 1. 目的および5層ハイブリッド検証アーキテクチャ
本規約は、RBAC・HITL承認・監査ログおよびモデル抽象化の整合性を担保するための最上位基準である。特定AIモデルへの依存や自己監査バイアスを防ぐため、`AGENTS.md` で定義された2-Track（L0〜L4）および交差運用モード（Mode 1 / Mode 2）Fail-Closed検証体制を `tools/universal-audit-core/run_pipeline_core.ps1` で運用する：
- **L0: 決定論的ゲート (`./gradlew check`)**: コンパイル検証、JUnit 5単体・統合テスト、Zero-Korean検証（`verifyZeroKorean`）、環境サニタイズ検証（`verifySanitization`）を実行する。
- **L1: ローカルファネル（`qwen4-unbound-128k:latest` / `qa-profile.json` 準拠）**: リモートGPU環境で規則別スキャンを実施し、欠陥検知時はクラウドAI呼出を遮断する。
- **L2: 独立並行アウターゲート（`Claude Sonnet 5.5` + `Codex CLI`）**: L1のPASS確認後、RBACバイパス・トランザクション境界・監査欠損・設定漏洩のクロス監査を実行する。
- **L3: 実証引用・相互反証および失敗テスト再現（Proof-First & Test Rebuttal）**: 指摘された失敗シナリオをJUnit 5テストで再現し、根拠のない推測を却下する。
- **L4: Fail-Closed判定および監査台帳保存**: 未解決のP0/P1欠陥が存在する場合は非ゼロ終了コードで遮断し、`audit/runs/` および `audit/finding_queue.json` に検証証跡を保存する。

## 2. 情報優先順位およびSSOT原則
1. ユーザーからの最新指示 ＞ 2. 本規約および `AGENTS.md` ＞ 3. ドメイン専門プロンプト（`prompts/`） ＞ 4. `docs/PROJECT_PLAN.md` ＞ 5. 実装コードおよびテスト。  
仕様の齟齬は独断で補完せずユーザーに確認する。

## 3. 高リスクルーティングおよびドメイン規約
`project_manifest.json` および `qa-profile.json` に基づき、以下のファイル群を含む差分は高リスクと判定してL2・L3検証へ昇格する：
- `*Service.java`, `*Controller.java`, `*Repository.java`, `*Security*.java`
- `*.sql`（Flywayマイグレーションおよび `pgvector` クエリ）
- `application*.yml`, `build.gradle`, `qa-profile.json`, `project_manifest.json`

## 4. インナーループ・アウターゲート規律およびコミット承認 (Fail-Closed)
1. 実装および修正の反復中はコスト0円の L0（`./gradlew check`）＋ L1（ローカルQwen）のみを反復し、L2（クラウド監査）はブランチまたはフェーズ締め時に1-Shotで実行する。
2. 外部CLIは `tools/universal-audit-core/call_ai.ps1` 等の承認済みラッパー経由でのみ呼び出す。
3. `git commit` および `git push` は日本語原文・韓国語対訳の事前提示後、ユーザーの明示的なコミット指示を確認してから実行する。

## 5. 多言語ガバナンスおよびZero-Korean・サニタイズゲート
GitHub公開成果物（`src/`, `README.md`, `AGENTS.md`, `GEMINI.md`, `.github/`, `prompts/`, `docs/`, `audit/evidence/EVIDENCE_REPORT.md`）はビジネス日本語（JA）または標準英語を正本とする。韓国語作業メモ・確認本は `*_KO*` 命名でローカル隔離し、`.gitignore` により追跡対象から除外する。ローカルユーザー名・絶対パス・プライベートIPの混入を禁止する。

## 6. 客観的エビデンス主義および誇張表現の排除
工学的に検証されていない絶対的保証や誇張表現を排除する。記述は実測メトリクス、JUnitテスト結果、ソース行番号等の物理的証拠のみに基づく。

## 7. 事前検証および日次1-Shot同期
コード変更時は対応するテストおよび `./gradlew check` の通過を必須とし、未検証スコープ（実DB未接続環境など）は明示的に分離して記録する。日次締め時は `docs/PROJECT_PLAN.md` と `audit/evidence/EVIDENCE_REPORT.md`・`audit/evidence/EVIDENCE_REPORT_DETAILED.md`（および各 `*_KO.md` 対照本）を単一バッチで同期し、`docs/daily_audit_temp.log` を整理する。

## 8. インラインPowerShell実行制限 (INCIDENT-62)
複数行や変数展開を伴うPowerShell処理は `scratch/` 配下にUTF-8スクリプト（`.ps1`）を作成し、`$ErrorActionPreference = 'Stop'` および UTF-8 宣言を付与して実行する。

## 9. 結果報告基準
報告は変更ファイル、実測トークン・速度数値、実行コマンドおよび終了結果に基づく簡潔なファクト報告とする。WARN/FAIL発生時は原因・影響範囲・残存リスクを明示する。

## 10. 作業開始と出力基準
3段階以上の作業は `update_steps` で進捗を可視化し、全作業完了時に最終結果を報告する。
