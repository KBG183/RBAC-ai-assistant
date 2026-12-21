# プロジェクト4 計画書：社内権限ベース AI 業務アシスタント（v1.0→v1.2 段階的拡張 / 全20パート）

## 1. 概要
- **目標**: Spring Boot + PostgreSQL（`pgvector`）+ ローカル Ollama（`qwen4-unbound-128k`、`bge-m3`）を基盤とする単一サーバー構成のエンタープライズ AI 業務アシスタントを構築する。まず v1.0（Phase 0\~6）で RBAC 適用型 RAG、HITL 承認、全件監査ログ、モデル抽象化、30 問自動評価セットを完結したうえで、v1.1（Phase 7）で個人業務データの Tool Calling・IDOR 防御・HITL 後続実行・文書投入 API を追加し、v1.2（Phase 8）でデモ Web UI・SSE ストリーミング・拡張評価まで完成させる。
- **構成**: 全 20 パート（v1.0: Part 1\~10、v1.1/v1.2 拡張: Part 11\~20、ローカル Docker 実行。AWS デプロイは対象外）。
- **UI 範囲**: v1.0 では REST API および最小限の疎通検証とし、v1.2（Phase 8）にてアカウント切替・SSE チャット・出典表示・承認トレイ・監査ログ閲覧を備えた軽量デモ Web UI を実装する。

## 2. コアアーキテクチャと 4 本柱
1. **権限ベース RAG（RBAC-Enforced RAG）**: ベクトル類似度ソート前の SQL `WHERE` 句にて認証済みユーザーの部署および役職レベルで `document_chunks` を事前フィルタリングし、回答に参照文書タイトル・ページ番号・チャンク ID の出典を付与する。
2. **承認型実行（HITL Approval Execution）**: AI の意図判定では `approval_requests` に `PENDING` 状態の起案のみを作成し、権限のある承認者による確認操作が行われた場合のみトランザクション内で状態遷移（`APPROVED` / `REJECTED`）および業務反映を実行する。
3. **監査ログおよびモデル抽象化**: すべての問い合わせ、参照チャンク ID、回答、モデル情報、レイテンシを `audit_logs` に記録し、`application.yml`（`app.ai.*`）の設定変更のみでローカル Ollama と商用 OpenAI 互換 API を切り替え可能にする。
4. **30 問自動評価および汎用エンジン連携**: `universal-audit-core`（`run_lab_benchmark.ps1` および AI / RAG `rule_packs`）と連携した 30 問の評価データセットにより、権限外文書の遮断率と出典根拠の正確性を数値で証明する。

## 3. 段階的拡張マイルストーン計画（v1.0 → v1.2）

| パート | フェーズ | 主な成果物 | 完了定義（DoD） |
|---|---|---|---|
| **Part 1** | Phase 0 \~ Phase 2（先行実装） | `docker-compose.yml`、Spring Boot 4.2.0 / Java 17 骨格、`V1__init.sql`、`universal-audit-core` 導入、OpenAI 互換 AI クライアント、`RagChunkRepository` / `RagQueryService`、`AssistantUserPrincipal`、`audit_logs` 全件・失敗経路記録 | `compileJava`、RAG 単体/WebMvc テスト、`verify_sanitization.ps1` が PASS し、初回・Phase 2 クロス監査指摘を解消済み |
| **Part 2** | Phase 1 堅牢化 & Phase 3（HITL） | チャンク単位 ACL 併用・`principal` 検証追加、`approval_requests` 状態機械（`PENDING` / `APPROVED` / `REJECTED`）、`ApprovalService` / `ApprovalController`、CI 向け `pgvector` 実 DB 統合テスト追加、サニタイズ基準厳格化 | 単体・WebMvc テスト、`verifyZeroKorean` / `verifySanitization`、L0\~L4 クロス監査 PASS（ローカル実機 `bge-m3` E2E は未実施・Phase 6 で検証） |
| **Part 3** | Phase 4: モデル抽象化・RAG 品質補強 | プロファイル切替、プロンプトインジェクション対策、出典ページ・引用メタデータ整備 | 設定切替・注入防御・出典メタデータテスト PASS |
| **Part 4** | Phase 5-1: 30 問評価セット & ランナー構築 | 部署遮断・役職遮断・出典精度（各 10 問以上）の構造化データセット作成、評価ランナー基盤実装 | データセット読込およびスタブ実行単体テスト PASS |
| **Part 5** | Phase 5-2: 自動評価計測 & エンジン還元 | 30 問評価レポート生成（権限外文書遮断率 %・根拠出典一致率 %・平均応答時間 ms）、`universal-audit-core` への AI / RAG ルールパック還元 | 定量 3 指標を含む評価レポート生成およびエンジン同期チェック PASS |
| **Part 6** | Phase 6-1: 実機 `pgvector` + `bge-m3` E2E 検証 | ローカル Docker（`pgvector`）+ Ollama（`bge-m3` / `qwen4-unbound-128k`）疎通、`contextLoads` および実機質疑応答ログ取得 | 実機 DB・実モデル結合 E2E テストおよび質疑ログ記録 PASS |
| **Part 7** | Phase 6-2: 境界・競合補強 & 全量 L0 収束 | 同時承認競合（2 件同時 approve → `200` / `409`）再現テスト、プロンプトインジェクション防御検証、`./gradlew check` 全テスト収束 | 同時実行・注入防御テストおよび `./gradlew check` 全ゲート PASS |
| **Part 8** | Phase 6-3: 全数マルチ AI クロス監査 | `qwen4-unbound-128k` + Codex（ユーザー明示指示時のみ Claude 追加）による L0\~L4 パイプライン実行、検出事項の `finding_queue.json` 登録 | マルチ AI 並列クロス監査完了・指摘台帳記録済み |
| **Part 9** | Phase 6-4: Finding Queue 解消 & 文書整備 | 未解決指摘の修正、`OPEN = 0` 達成、`README.md` へ `要求→RBAC→pgvector→HITL` 構成図・API 入出力 JSON 例・評価サマリー整備 | `manage_finding_queue.ps1` `OPEN = 0`、README 整合確認 PASS |
| **Part 10** | Phase 6-5: v1.0 最終証跡確定 & 基準線締め | `EVIDENCE_REPORT.md` v1.0 版確定、`run_pipeline_core.ps1` 最終 PASS、4 大整合性検証 | 全ゲート PASS・実機 `RUN_LIVE_E2E=true` 1 回確認・Working Tree Clean・リモート同期完了 |
| **Part 11\~12** | Phase 7-1 (v1.1): 個人業務テーブル & IDOR 防御 | `payroll_records` / `leave_balances` 等スキーマ追加、`user_id == principal` 所有権検証ロジック・テスト | 他者データ参照遮断（IDOR）単体・DB 結合テスト PASS |
| **Part 13\~14** | Phase 7-2 (v1.1): Tool Calling & HITL 後続実行器 | RAG / 個人 Tool / HITL 意図ルーティング、`APPROVED` 遷移時の業務反映 Executor・二重実行防止 | Tool 意図ルーティング（モック `ChatClient` 検証。実機 Ollama Tool 呼出は未検証）・承認後反映・競合防止・タイムアウト/実行例外ロールバック及び監査ログテスト PASS |
| **Part 15** | Phase 7-3 (v1.1): 文書投入 API & クロス監査 | 管理者向け文書アップロード→分割→`bge-m3` 登録 API、Phase 7 クロス監査・是正 | 文書投入 E2E・形式/サイズ超過及び埋込失敗時ロールバックテスト・L0/L1/L2 指摘解消 PASS |
| **Part 16\~17** | Phase 8-1 (v1.2): デモ Web UI & SSE ストリーミング | 部署・役職アカウント切替、SSE チャット（出典表示）、HITL 承認トレイ、監査ログ画面 | MockMvc SSE 統合テスト + 核心 1 フロー（アカウント切替→RAG→承認→監査）ブラウザ E2E 確認 PASS |
| **Part 18** | Phase 8-2 (v1.2): 拡張評価セット & 計測 | 既存 30 問＋Tool IDOR 遮断・誤呼出検証を含む拡張評価ベンチマーク実行 | 拡張評価定量レポート生成およびエンジン同期 PASS |
| **Part 19\~20** | Phase 8-3 (v1.2): 最終全数監査 & リリース締め | 全数マルチ AI 監査（`Qwen + Codex`、必要時 `Claude`）、`OPEN = 0`、`README.md`・`docs/EVIDENCE_REPORT*.md` 最終化 | 全ゲート PASS・実機 `RUN_LIVE_E2E=true` 1 回確認・Working Tree Clean・最終タグ/リモート同期完了 |

## 4. 品質・ガバナンスゲート（`universal-audit-core`）
- **L0**: `verify_sanitization.ps1`（機密情報 / PII / 日本語・文字種検査）、`check_engine_sync.ps1 -ManifestOnly`、`verify_commit_msg.ps1`。
- **L1\~L4**: `run_pipeline_core.ps1` + `manage_finding_queue.ps1`（`audit/finding_queue.json`）。
- **Proof Tests**: v1.0 では `governance.proof_tests` は未登録（`[]`）かつエンジン側の強制検証は未実装であり、v1.1 以降のエンジン対応後にコアとなる RBAC・HITL・監査ログのテストを登録・有効化する予定。
