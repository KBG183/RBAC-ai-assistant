# Enterprise RBAC AI Assistant 品質検証パイプライン 運用規約 v1.0 (Core Constitution)

施行日: 2026-12-10  
適用対象: 社内権限ベースAI業務アシスタント（Spring Boot 4.2 + PostgreSQL `pgvector` + Ollama）の実装および5層ハイブリッドAI検証システム

---

## 1. 目的および5層ハイブリッド検証アーキテクチャ
本規約は、RBAC・HITL承認・監査ログおよびモデル抽象化の整合性を担保するための最上位基準である。特定AIモデルへの依存や自己監査バイアスを防ぐため、`AGENTS.md` で定義された2-Track（L0〜L4）および交差運用モード（Mode 1 / Mode 2）Fail-Closed検証体制を `tools/universal-audit-core/run_pipeline_core.ps1` で運用する：
- **L0: 決定論的ゲート (`./gradlew check`)**: コンパイル検証、JUnit 5単体・統合テスト、Zero-Korean検証（`verifyZeroKorean`）、環境サニタイズ検証（`verifySanitization`）を実行する。
- **L1: 無料並列インナーループ（`Qwen` `qwen4-unbound-128k:latest` + `Nvidia` `z-ai/glm-5.3-flash`（`nvidia/nemotron-3-ultra-550b-a55b` HTTP 400 `DEGRADED` のため一時切替）/ `qa-profile.json` 準拠）**: コスト0円の並列監査を実施し、P0/P1欠陥検知時はクラウドAI呼出を遮断する。
- **L2: 独立並行アウターゲート（L1結果再利用 + 既定 `Codex CLI`；`Claude` はユーザーの明示的な指示がある場合のみ `-IncludeClaude` で追加）**: L1のPASS確認後、RBAC/IDORバイパス・トランザクション境界・監査欠損・設定漏洩のクロス監査を実行する。
- **L3: 実証引用・相互反証および失敗テスト再現（Proof-First & Test Rebuttal）**: 指摘された失敗シナリオをJUnit 5テストで再現し、根拠のない推測を却下する。
- **L4: Fail-Closed判定および監査台帳保存**: 未解決のP0/P1欠陥が存在する場合は非ゼロ終了コードで遮断し、`P2`/advisory 指摘は `l4_advisory_findings.json` へ非遮断分離した上で、`audit/runs/` および `audit/finding_queue.json` に検証証跡を保存し、`docs/EVIDENCE_REPORT.md` に要約を記録する。

## 2. 情報優先順位およびSSOT原則
1. ユーザーからの最新指示 ＞ 2. 本規約 ＞ `AGENTS.md`（施行細則。両者が衝突する場合は本規約を優先する） ＞ 3. ドメイン専門プロンプト（`prompts/`） ＞ 4. `docs/PROJECT_PLAN.md` ＞ 5. 実装コードおよびテスト。  
仕様の齟齬は独断で補完せずユーザーに確認する。

## 3. 高リスクルーティングおよびドメイン規約
`project_manifest.json`（`risk_routing.high_risk_patterns`）および `qa-profile.json`（`funnel.high_risk_patterns`）の統一パターン定義に基づき、以下のファイル群を含む差分は高リスクと判定してL2・L3検証へ昇格する：
- `*Service.java`, `*ServiceImpl.java`, `*Controller.java`, `*Advice.java`, `*Executor.java`, `*ExceptionHandler.java`, `*Repository.java`, `*Mapper*`, `*Security*.java`
- `*.sql`（Flywayマイグレーションおよび `pgvector` クエリ）
- `application*.yml`, `application*.yaml`, `application*.properties`, `build.gradle*`, `qa-profile.json`, `project_manifest.json`

## 4. インナーループ・アウターゲート規律およびコミット承認 (Fail-Closed)
1. 各パートの標準開発ループは **事前検収（設計・DDL・権限境界の L2 点検: `Qwen + Nvidia + Codex`） → 実装 → 事後検収（L0 + L1 反復収束後、締め時に L2）** とし、実装反復中はコスト0円の L0（`./gradlew check`）＋ L1（`Qwen + Nvidia` 並列）のみを反復する。
2. 外部CLIは `tools/universal-audit-core/call_ai.ps1` 等の承認済みラッパー経由でのみ呼び出す。
3. `git commit` および `git push` は日本語原文・韓国語対訳の事前提示後、ユーザーの明示的なコミット指示を確認してから実行する。

## 5. 多言語ガバナンスおよびZero-Korean・サニタイズゲート
GitHub公開成果物（`src/`, `README.md`, `AGENTS.md`, `GEMINI.md`, `.github/`, `prompts/`, `docs/`）はビジネス日本語（JA）または標準英語を正本とする。韓国語作業メモ・確認本は `*_KO*` 命名でローカル隔離し、`.gitignore` により追跡対象から除外する。ローカルユーザー名・絶対パス・プライベートIPの混入を禁止する。

## 6. 客観的エビデンス主義および誇張表現の排除
工学的に検証されていない絶対的保証や誇張表現を排除する。記述は実測メトリクス、JUnitテスト結果、ソース行番号等の物理的証拠のみに基づく。

## 7. 事前検証および1-Shot文書同期プロトコル
コード変更時は対応するテストおよび `./gradlew check` の通過を必須とし、未検証スコープ（実DB未接続環境など）は明示的に分離して記録する。`1-Shot同期`（ワンショット同期）指示時は以下を単一バッチで実行する：
1. **詳細証跡書 `§2` 6行表記録義務**: 要約版のみを更新せず、`docs/EVIDENCE_REPORT_DETAILED*.md` の `§2` へ当日の事象を6行表形式（`発生日時・ツール/モデル`・`エラー/所見`・`根本原因`・`是正措置`・`再発防止・改善策`・`検証証明`）で記録し、Part/Phase体系と整合させる。
2. **役割分離（ローカルQwen初稿＋Nvidia 550B・Antigravity交差検収）**: 証跡詳細初稿の生成はローカルQwen（`qa-profile.json` 準拠）へ委任し、Nvidia 550B（論理・網羅性・Part/Phase整合）および Antigravity（ファイルパス・行番号・実測数値・ビルドゲート整合性）が並列で交差検収した上で反映する。
3. **日韓4種同時同期・§3〜§6実測反映とゲート検証**: `docs/EVIDENCE_REPORT.md` / `docs/EVIDENCE_REPORT_KO.md` / `docs/EVIDENCE_REPORT_DETAILED.md` / `docs/EVIDENCE_REPORT_DETAILED_KO.md`（および計画変更時は `docs/PROJECT_PLAN*.md`）を同時に同期し、詳細証跡書の `§3`（`audit/runs/` 集計）・`§4`（`finding_queue.json` 全件台帳）・`§5`（`audit/evidence/*` アーカイブ）・`§6`（検証済み範囲と残存未検証スコープ）を実測値と一致させた上で、`docs/daily_audit_temp.log` を整理し `./gradlew check` の通過を確認する。

## 8. インラインPowerShell実行制限 (INCIDENT-62)
複数行や変数展開を伴うPowerShell処理は `scratch/` 配下にUTF-8スクリプト（`.ps1`）を作成し、`$ErrorActionPreference = 'Stop'` および UTF-8 宣言を付与して実行する。

## 9. 結果報告基準
報告は変更ファイル、実測トークン・速度数値、実行コマンドおよび終了結果に基づく簡潔なファクト報告とする。WARN/FAIL発生時は原因・影響範囲・残存リスクを明示する。

## 10. 作業開始と出力基準
3段階以上の作業は `update_steps` で進捗を可視化し、全作業完了時に最終結果を報告する。
