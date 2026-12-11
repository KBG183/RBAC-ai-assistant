# プロジェクトエージェント運用規定およびハイブリッドAI検証パイプライン規約

## 0. 基本原則およびコミュニケーション規約
1. **指示受領およびロードマップの事前提示**:
   - 変更・リファクタリング・検証に着手する際は、作業目的（What & Why）および実行ロードマップを事前に明示する。
2. **表記保護**:
   - 時間範囲や数値範囲の表記にはバッククォート（例: `18:00 ~ 23:00`）またはエスケープを使用し、取り消し線の誤発生を防止する。
3. **ローカル監査モデル**:
   - メインモデル: `qwen4-unbound-128k:latest`（`qa-profile.json` `models.qwen_model` 準拠、リモートGPU環境）
   - 最上位規約: `GEMINI.md` を最上位SSOTとし、本規約はその施行細則として機能する。

---

## 1. 統一多層ハイブリッド検証アーキテクチャ（2-Track & Cross-Role Mode）
単一障害点および自己監査バイアスを排除するため、決定論的静的解析と多重AIによるFail-Closedパイプラインを `tools/universal-audit-core/run_pipeline_core.ps1` 経由で運用する：

- **運用モード（Cross-Role Operation Modes）**:
  - **Mode 1（標準・Antigravity主導）**: 実装者＝Antigravity / L2・L3監査陣＝`Qwen + Claude + Codex`
  - **Mode 2（Codex主導）**: 実装者＝OpenAI Codex / L2・L3監査陣＝`Qwen + Claude + Antigravity`
- **L0: 決定論的ゲート（`./gradlew check`）**:
  - コンパイル検証、JUnit 5単体/統合テスト、`verifyZeroKorean`、`verifySanitization` を実行。
- **L1: 日常インナーループ（ローカル Qwen 単独）**:
  - 費用0円。`run_pipeline_core.ps1 -ManifestPath project_manifest.json -LocalOnly` または `audit_with_hermes.ps1` で反復実行。
- **L2: マスターアウターゲート（Claude + Codex）**:
  - Phase 3以降は `run_pipeline_core.ps1 -ManifestPath project_manifest.json -IncludeClaude` により `audit/finding_queue.json` と連動して1-Shot実行。
- **L3: 実証引用・失敗テスト再現（Proof-First）**:
  - 指摘された失敗シナリオは失敗するJUnit 5テストとして再現し、`./gradlew check` で機械検証する。
- **L4: Fail-Closed判定および監査台帳保存**:
  - 未解決のP0/P1欠陥が残存する場合は非ゼロ終了コードで遮断し、`audit/runs/` および `audit/evidence/EVIDENCE_REPORT.md` に記録する。

---

## 2. 5段階検証プロセス

```mermaid
flowchart LR
    A["L0: Deterministic Gate<br>(./gradlew check)"] --> B["L1: Inner Loop<br>(Local Qwen)"]
    B --> C["L2: Independent Parallel<br>(Qwen + Claude + Codex)"]
    C --> D["L3: Proof-First Rebuttal<br>(JUnit 5 / Cross-Judge)"]
    D --> E["L4: Fail-Closed Gate<br>(Evidence & Ledger)"]
```

---

## 3. 10日間スプリントロードマップ（`docs/PROJECT_PLAN.md` 連動）

| 日次 | 状態 | フェーズ / 実装対象 | 主な成果物・検証内容 |
|:---:|:---:|---|---|
| **Day 1** | **完了** | Phase 1-2: 基盤・認証RBAC・監査基盤 | Spring Boot 4.2 + `pgvector` スキーマ、OpenAI互換AIクライアント、`AssistantUserPrincipal` RBAC事前フィルタ、`audit_logs` 全件・失敗経路記録、クロス監査是正 |
| **Day 2** | **完了** | Phase 1 堅牢化 & Phase 3: HITL 承認ワークフロー | `approval_requests` 状態機械（`PENDING` / `APPROVED` / `REJECTED`）、作成者・承認者分離、二重承認防止、L0~L4 クロス監査 PASS |
| **Day 3** | **予定** | Phase 4: モデル抽象化・RAG品質補強 | プロファイル切替、プロンプトインジェクション対策、出典ページ・引用メタデータ整備 |
| **Day 4-5** | **予定** | Phase 5: 30問自動評価セット | 権限外文書遮断率・根拠整合性ベンチマーク、`universal-audit-core` 連携評価 |
| **Day 6-10** | **予定** | Phase 6: 統合テスト・証跡完成 | 実DB（`pgvector`）統合テスト、全数クロス監査、ポートフォリオ最終整備 |
