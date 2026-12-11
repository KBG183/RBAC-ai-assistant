# プロジェクト4 計画書：社内権限ベース AI 業務アシスタント（2週間 / 10日スプリント）

## 1. 概要
- **目標**: Spring Boot + PostgreSQL（`pgvector`）+ ローカル Ollama（`qwen4-unbound-128k`、`bge-m3`）を基盤とする単一サーバー構成のエンタープライズ AI バックエンドを構築する。RBAC 適用型 RAG、Human-in-the-Loop（HITL）承認、全件監査ログ、AI プロバイダー抽象化、および `universal-audit-core` と連携した 30 問自動評価セットを実装する。
- **期間**: 10 営業日（2 週間、ローカル Docker 実行。AWS デプロイは対象外）。
- **UI 範囲**: REST API および最小限の静的 / API 動作確認のみ（独立した SPA フロントエンドは対象外）。

## 2. コアアーキテクチャと 4 本柱
1. **権限ベース RAG（RBAC-Enforced RAG）**: ベクトル類似度ソート前の SQL `WHERE` 句にて認証済みユーザーの部署および役職レベルで `document_chunks` を事前フィルタリングし、回答に参照文書タイトル・ページ番号・チャンク ID の出典を付与する。
2. **承認型実行（HITL Approval Execution）**: AI の意図判定では `approval_requests` に `PENDING` 状態の起案のみを作成し、権限のある承認者による確認操作が行われた場合のみトランザクション内で状態遷移（`APPROVED` / `REJECTED`）および業務反映を実行する。
3. **監査ログおよびモデル抽象化**: すべての問い合わせ、参照チャンク ID、回答、モデル情報、レイテンシを `audit_logs` に記録し、`application.yml`（`app.ai.*`）の設定変更のみでローカル Ollama と商用 OpenAI 互換 API を切り替え可能にする。
4. **30 問自動評価および汎用エンジン連携**: `universal-audit-core`（`run_lab_benchmark.ps1` および AI / RAG `rule_packs`）と連携した 30 問の評価データセットにより、権限外文書の遮断率と出典根拠の正確性を数値で証明する。

## 3. 10 日間マイルストーン計画

| 日程 | フェーズ | 主な成果物 | 完了定義（DoD） |
|---|---|---|---|
| **Day 1** | Phase 0 \~ Phase 2（先行実装） | `docker-compose.yml`、Spring Boot 4.2.0 / Java 17 骨格、`V1__init.sql`、`universal-audit-core` 導入、OpenAI 互換 AI クライアント、`RagChunkRepository` / `RagQueryService`、`AssistantUserPrincipal`、`audit_logs` 全件・失敗経路記録 | `compileJava`、RAG 単体/WebMvc テスト、`verify_sanitization.ps1` が PASS し、初回・Phase 2 クロス監査指摘を解消済み |
| **Day 2** | Phase 1 堅牢化 & Phase 3（HITL） | チャンク単位 ACL 併用・`principal` 検証追加、`approval_requests` 状態機械（`PENDING` / `APPROVED` / `REJECTED`）、`ApprovalService` / `ApprovalController`、CI 向け `pgvector` 実 DB 統合テスト追加、サニタイズ基準厳格化 | 単体・WebMvc テスト、`verifyZeroKorean` / `verifySanitization`、L0\~L4 クロス監査 PASS（ローカル実機 `bge-m3` E2E は未実施・Phase 6 で検証） |
| **Day 3** | Phase 4: モデル抽象化・RAG 品質補強 | プロファイル切替、プロンプトインジェクション対策、出典ページ・引用メタデータ整備 | 設定切替・注入防御・出典メタデータテスト PASS |
| **Day 4** | Phase 5-1: 30 問評価セット & ランナー構築 | 部署遮断・役職遮断・出典精度（各 10 問以上）の構造化データセット作成、評価ランナー基盤実装 | データセット読込およびスタブ実行単体テスト PASS |
| **Day 5** | Phase 5-2: 自動評価計測 & エンジン還元 | 30 問評価レポート生成（権限外文書遮断率 %・根拠出典一致率 %・平均応答時間 ms）、`universal-audit-core` への AI / RAG ルールパック還元 | 定量 3 指標を含む評価レポート生成およびエンジン同期チェック PASS |
| **Day 6** | Phase 6-1: 実機 `pgvector` + `bge-m3` E2E 検証 | ローカル Docker（`pgvector`）+ Ollama（`bge-m3` / `qwen4-unbound-128k`）疎通、`contextLoads` および実機質疑応答ログ取得 | 実機 DB・実モデル結合 E2E テストおよび質疑ログ記録 PASS |
| **Day 7** | Phase 6-2: 境界・競合補強 & 全量 L0 収束 | 同時承認競合（2 件同時 approve → `200` / `409`）再現テスト、プロンプトインジェクション防御検証、`./gradlew check` 全テスト収束 | 同時実行・注入防御テストおよび `./gradlew check` 全ゲート PASS |
| **Day 8** | Phase 6-3: 全数マルチ AI クロス監査 | `qwen4-unbound-128k` + Codex + Claude による L0\~L4 パイプライン実行、検出事項の `finding_queue.json` 登録 | 3 モデル並列クロス監査完了・指摘台帳記録済み |
| **Day 9** | Phase 6-4: Finding Queue 解消 & 文書整備 | 未解決指摘の修正、`OPEN = 0` 達成、`README.md` へ `要求→RBAC→pgvector→HITL` 構成図・API 入出力 JSON 例・評価サマリー整備 | `manage_finding_queue.ps1` `OPEN = 0`、README 整合確認 PASS |
| **Day 10** | Phase 6-5: 最終証跡確定 & リリース締め | `EVIDENCE_REPORT.md` 最終版確定（Claude 実モデル名表記の統一含む）、`run_pipeline_core.ps1` 最終 PASS、4 大整合性検証 | 全ゲート PASS・Working Tree Clean・リモート同期完了 |

## 4. 品質・ガバナンスゲート（`universal-audit-core`）
- **L0**: `verify_sanitization.ps1`（機密情報 / PII / 日本語・文字種検査）、`check_engine_sync.ps1 -ManifestOnly`、`verify_commit_msg.ps1`。
- **L1\~L4**: `run_pipeline_core.ps1` + `manage_finding_queue.ps1`（`audit/finding_queue.json`）。
- **Proof Tests**: コアとなる RBAC・HITL・監査ログのテストを `project_manifest.json`（`governance.proof_tests`）に登録する。
