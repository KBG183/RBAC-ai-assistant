# プロジェクトエージェント運用規定およびハイブリッドAI検証パイプライン規約

## 0. 基本原則およびコミュニケーション規約
1. **指示受領およびロードマップの事前提示**:
   - 変更・リファクタリング・検証に着手する際は、作業目的（What & Why）および実行ロードマップを事前に明示する。
2. **表記保護**:
   - 時間範囲や数値範囲の表記にはバッククォート（例: `18:00 ~ 23:00`）またはエスケープを使用し、取り消し線の誤発生を防止する。
3. **ローカル監査モデル**:
   - メインモデル: `qwen4-unbound-128k:latest`（`qa-profile.json` `models.qwen_model` 準拠、リモートGPU環境）
   - 最上位規約: `GEMINI.md` を最上位SSOTとし、本規約はその施行細則として機能する。
4. **プロジェクト固有設定（グローバル規則からの上書き）**:
   - Codexモデル: `gpt-6.3-astra`（`qa-profile.json` `models.codex_default_model` 準拠。グローバル既定 `gpt-6.2-sol` を上書き）。
   - 外部AI呼出ラッパー: `tools/universal-audit-core/call_ai.ps1`（グローバル規則記載の `tools/scripts/call_codex.ps1` は本プロジェクトに存在しない）。
   - Mode 2 受領書: `scratch/antigravity_review.json` はローカル生成物であり、`scratch/` は追跡対象外のためMode 2実行時のみ作成する。
   - `git push` / 削除は `.agents/hooks` により直接実行が遮断されるため、`tools/universal-audit-core/git_push_and_watch.ps1` / `move_to_recycle_bin.ps1` を使用する。

---

## 1. 統一多層ハイブリッド検証アーキテクチャ（2-Track & Cross-Role Mode）
単一障害点および自己監査バイアスを排除するため、決定論的静的解析と多重AIによるFail-Closedパイプラインを `tools/universal-audit-core/run_pipeline_core.ps1` 経由で運用する：

- **運用モード（Cross-Role Operation Modes）**:
  - **Mode 1（標準・Antigravity主導）**: 実装者＝Antigravity / L2・L3監査陣＝`Qwen + Codex`（ユーザーの明示的な指示がある場合のみ `-IncludeClaude` で `Claude` を追加）
  - **Mode 2（Codex主導）**: 実装者＝OpenAI Codex / L2・L3監査陣＝`Qwen + Antigravity`（ユーザーの明示的な指示がある場合のみ `Claude` を追加）
- **L0: 決定論的ゲート（`./gradlew check`）**:
  - コンパイル検証、JUnit 5単体/統合テスト、`verifyZeroKorean`、`verifySanitization` を実行。
- **L1: 日常インナーループ（`Qwen` + `Nvidia 550B` 無料並列）**:
  - 費用0円。`qwen4-unbound-128k:latest`（ローカル/リモートGPU）と `nvidia/nemotron-3-ultra-550b-a55b`（無料API枠）を `run_pipeline_core.ps1 -ManifestPath project_manifest.json -LocalOnly` で並列実行する。設計・スクリプト・文書・実装のインナーループは L0 + L1（`-LocalOnly`）で収束させる。
- **L2: マスターアウターゲート（L1結果再利用 + 既定 `Codex`、ユーザーの明示的な指示がある場合のみ `-IncludeClaude` で `Claude` を追加）**:
  - `run_pipeline_core.ps1 -ManifestPath project_manifest.json` により `audit/finding_queue.json` と連動し、L1 の `Qwen + Nvidia` 結果を再利用しつつ `Codex` の1-Shot実行をマイルストーン／フェーズ締め時に標準適用する（`P2`/advisory 指摘は `l4_advisory_findings.json` へ非遮断分離し、`P0/P1` のみを遮断対象とする）。
- **L3: 実証引用・失敗テスト再現（Proof-First）**:
  - 指摘された失敗シナリオは失敗するJUnit 5テストとして再現し、`./gradlew check` で機械検証する。
- **L4: Fail-Closed判定および監査台帳保存**:
  - 未解決のP0/P1欠陥が残存する場合は非ゼロ終了コードで遮断し、`audit/runs/` および `audit/finding_queue.json` に保存し、`docs/EVIDENCE_REPORT.md` に記録する。

---

## 2. 5段階検証プロセス

```mermaid
flowchart LR
    A["L0: Deterministic Gate<br>(./gradlew check)"] --> B["L1: Inner Loop<br>(Qwen + Nvidia 550B)"]
    B --> C["L2: Outer Gate<br>(L1 Reuse + Codex)"]
    C --> D["L3: Proof-First Rebuttal<br>(JUnit 5 / Cross-Judge)"]
    D --> E["L4: Fail-Closed Gate<br>(Evidence & Ledger)"]
```

### パート標準開発ループ（事前検収 → 実装 → 事後検収）
1. **事前検収**: 実装着手前に設計案・DDL・セキュリティ境界（RBAC・IDOR・トランザクション）を **L2（`Qwen + Nvidia 550B + Codex(gpt-6.3-astra)`）** で事前点検する。
2. **実装**: 事前検収の指摘事項を反映し、コード・マイグレーション・テストを実装する（Mode 1 / Mode 2）。実装中の修正反復はコスト0円の L0（`./gradlew check`）＋ L1（`Qwen + Nvidia 550B` 並列）で収束させる。
3. **事後検収**: 実装後に L0＋L1 で収束させたうえで、パート／マイルストーン締め時に L2（`Codex` 1-Shot）および L3/L4（`OPEN = 0`）で完了とする。

---

## 3. 段階的拡張ロードマップ（v1.0 → v1.2 / 全20パート、`docs/PROJECT_PLAN.md` 連動）

| パート | 状態 | フェーズ / 実装対象 | 主な成果物・検証内容 |
|:---:|:---:|---|---|
| **Part 1** | **完了** | Phase 0-2: 基盤・認証RBAC・監査基盤 | Spring Boot 4.2 + `pgvector` スキーマ、OpenAI互換AIクライアント、`AssistantUserPrincipal` RBAC事前フィルタ、`audit_logs` 全件・失敗経路記録、クロス監査是正 |
| **Part 2** | **完了** | Phase 1 堅牢化 & Phase 3: HITL 承認ワークフロー | `approval_requests` 状態機械（`PENDING` / `APPROVED` / `REJECTED`）、作成者・承認者分離、二重承認防止、L0~L4 クロス監査 PASS |
| **Part 3** | **完了** | Phase 4: モデル抽象化・RAG品質補強 | プロファイル切替（`ollama`/`openai`）、プロンプトインジェクション対策（`PromptInjectionGuard`）、出典ページ・引用メタデータ整備、L0/L1 PASS |
| **Part 4** | **完了** | Phase 5-1: 30問評価セット & ランナー構築 | 部署遮断10問・役職遮断10問・出典精度10問の構造化データセット（`rag_eval_dataset_30.json`）、`EvalDatasetLoader` / `RagEvaluationRunner`、事前・事後 L0\~L4 クロス監査是正済み |
| **Part 5** | **完了** | Phase 5-2: 自動評価計測 & エンジン還元 | 30問ベンチマーク実行、`universal-audit-core` AI/RAGルールパック追加 |
| **Part 6** | **完了** | Phase 6-1: 実機 `pgvector` + `bge-m3` E2E | ローカル実機DB・Ollama疎通、`contextLoads`・`LivePgvectorOllamaE2ETest`・実機E2Eログ記録 |
| **Part 7** | **完了** | Phase 6-2: 境界・競合補強 & 全量L0収束 | 同時承認競合（`200`/`409`）・プロンプト注入・境界テスト拡充、`@Profile("dev")` 冪等シーダー、`./gradlew check` 全体収束 |
| **Part 8** | **完了** | Phase 6-3: 全数マルチAIクロス監査 | `qwen4-unbound-128k` + Codex 並列監査（ユーザー明示指示時のみ Claude 追加）、`finding_queue.json` 登録 |
| **Part 9** | **完了** | Phase 6-4: Finding Queue解消 & 文書整備 | 指摘解消（`OPEN = 0`）、`README.md` 最終整備 |
| **Part 10** | **完了** | Phase 6-5: v1.0 最終証跡確定 & 基準線締め | `EVIDENCE_REPORT.md` v1.0確定、4大整合性検証・実機 `RUN_LIVE_E2E=true`・最終ゲートPASS |
| **Part 11\~12** | **完了** | Phase 7-1 (v1.1): 個人業務テーブル & IDOR防御 | `payroll_records` / `leave_balances` 追加、`user_id == principal` 所有権検証・全経路監査・単体/結合テスト |
| **Part 13\~14** | **予定** | Phase 7-2 (v1.1): Tool Calling & HITL後続実行器 | 意図ルーティング（RAG / 個人Tool / HITL）、`APPROVED` 後の業務反映Executor・重複実行/タイムアウト耐性テスト |
| **Part 15** | **予定** | Phase 7-3 (v1.1): 文書投入API & クロス監査 | 管理者文書アップロード→分割→`bge-m3` 登録API、異常系ロールバックテスト、L0/L1/L2監査・是正 |
| **Part 16\~17** | **予定** | Phase 8-1 (v1.2): デモWeb UI & SSEストリーミング | アカウント切替・SSEチャット・出典表示・HITL承認トレイ・監査ログ画面、MockMvc SSE + 核心1フローブラウザE2E |
| **Part 18** | **予定** | Phase 8-2 (v1.2): 拡張評価セット計測 | RAG RBAC + Tool IDOR遮断・誤呼出検証の拡張評価実行・定量計測 |
| **Part 19\~20** | **予定** | Phase 8-3 (v1.2): 最終全数監査 & リリース締め | `Qwen + Codex`（ユーザー明示指示時のみ `Claude`）全数監査、`OPEN = 0`、実機 `RUN_LIVE_E2E=true`、`README.md`・`docs/EVIDENCE_REPORT*.md` 最終化 |
