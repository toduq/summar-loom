# Summar Loom

**JDKだけで動く、virtual thread前提のJava Webフレームワーク。**

HTTPサーバー、JSON、PostgreSQL / MySQL / Redis / Elasticsearchのドライバ、HTTPクライアントまでを自前で実装し、実行時の外部依存をゼロにします。並行処理とプロトコルの状態遷移は[Quint](https://github.com/quint-co/quint)で仕様化し、検証した仕様と実装を突き合わせながら開発します。

> [!IMPORTANT]
> **現在は設計段階で、動くコードはまだありません。** このREADMEは設計書を兼ねており、以下のAPI、モジュール、コマンドは特記がない限り「これから作るもの」です。

## なぜ作るのか

Spring BootはJavaのWeb開発の事実上の標準ですが、小さなアプリケーションでも多数の推移的依存を抱えます。その結果、使っていない機能の脆弱性でも調査、更新、再テスト、リリースに追われます。

Summar Loomは、よく使う機能に絞って1つのリポジトリで実装し、更新対象を **JDKとSummar Loomの2つ** に減らします。

### トレードオフ

依存をなくしても、脆弱性そのものがなくなるわけではありません。広く使われているライブラリの実績を手放し、責任を自分たちで引き受けることになります。未発見の脆弱性はCVEスキャナにも出ません。そのため、次の3つを設計の前提にします。

- **小さく保つ。** 機能の網羅より、読み切れるコード量を優先する
- **暗号は作らない。** TLS、ハッシュ、署名、乱数はJDKのJSSE / JCAを使う
- **検証を開発の中心に置く。** Quint、ファジング、実サーバーでのテストを省略できない工程にする

virtual threadベースの[Helidon](https://helidon.io/)や、依存ゼロの[Minum](https://github.com/byronka/minum)という先行例もあります。Summar Loomの特徴は、DBドライバまで含めて自前で持つことと、形式仕様を開発工程に組み込むことです。

## 設計原則

| 原則 | 内容 |
|---|---|
| 実行時依存ゼロ | 使うのはJDKのモジュールだけ。`java.sql`（JDBC）と`java.net.http`も使わない |
| Java 25以上 | JDK 25でpreviewのAPIは使わない。Structured Concurrencyは正式化まで公開APIに出さない |
| Blocking I/Oのみ | 1タスク = 1 virtual thread。`Future`、コールバック、Reactive APIは公開しない |
| 明示的に組み立てる | クラスパス走査、アノテーションDI、AOPプロキシ、自動設定は持たない。`main`を読めば構成が分かる |
| 上限と期限が必須 | すべてのI/Oに期限、すべてのバッファ、キュー、プールに上限を設ける。無制限はデフォルトにしない |
| 安全側に倒す | 状態が不確かな接続は再利用せず破棄する。結果が不明な処理は成功とも失敗とも偽らない |

「依存ゼロ」は利用者に届く成果物についての約束です。ビルドとテストではMaven、JUnit、Quint、Dockerなどを使いますが、公開するJARとPOMの依存には現れません。

### やらないこと

- Servlet、JDBC、Spring APIとの互換
- ORM（SQLとrecordのマッピングまでを提供）
- Reactive / 非同期API
- Java 24以前のサポート
- TLSや暗号アルゴリズムの独自実装
- HTTP/3（JDKに公開のQUIC APIがないため）

## 目指す書き心地

```java
import module summar.app;
import module summar.postgres;
import module summar.web;

record User(long id, String name) {}
record CreateUser(String name) {}

void main() {
    var config = Config.fromEnv();

    var db = Postgres.open(config.require("DATABASE_URL"), options -> options
            .maxConnections(20)
            .acquireTimeout(Duration.ofSeconds(2))
            .queryTimeout(Duration.ofSeconds(5)));

    var router = Router.create()
            .use(Middleware.requestId(), Middleware.accessLog())
            .get("/users/{id}", req -> db
                    .query("SELECT id, name FROM users WHERE id = $1", req.path("id").asLong())
                    .optional(User.class)
                    .map(Response::json)
                    .orElseGet(Response::notFound))
            .post("/users", req -> {
                var input = req.json(CreateUser.class);
                var user = db.transaction(tx -> tx
                        .query("INSERT INTO users (name) VALUES ($1) RETURNING id, name", input.name())
                        .single(User.class));
                return Response.created("/users/" + user.id(), user);
            });

    // SIGTERM時は、新規受付の停止 → 処理中リクエストの完了待ち → dbのclose の順に終了する
    App.create()
            .manage(db)
            .http(8080, router)
            .run();
}
```

- 値は常にバインドパラメータとしてSQLと分けて送る。文字列への埋め込みは行わない
- トランザクションは正常終了でcommit、例外でrollbackする
- commitの応答前に切断された場合は、専用の`CommitUnknownException`で「結果不明」を伝える

## プロジェクト構成

1リポジトリ、1バージョンのMavenマルチモジュール構成です。1つのMavenモジュールが1つのJPMSモジュールに対応し、必要なものだけを選べます。

```text
summar-loom/
├── pom.xml
├── bom/                       # summar-bom: 全モジュールのバージョンを揃える
├── modules/
│   ├── summar-core/           # 接続、TLS、期限、上限付きバッファ、接続プール、計測の共通API
│   ├── summar-json/           # JSONの読み書き、recordとのマッピング
│   ├── summar-http/           # サーバーとクライアントで共有するHTTPの型とcodec
│   ├── summar-http-server/    # HTTPサーバー
│   ├── summar-http-client/    # HTTPクライアント
│   ├── summar-sql/            # Row、recordマッピング、トランザクション、マイグレーション
│   ├── summar-postgres/       # PostgreSQLドライバ
│   ├── summar-mysql/          # MySQLドライバ
│   ├── summar-redis/          # Redisドライバ
│   ├── summar-elasticsearch/  # Elasticsearchクライアント
│   ├── summar-web/            # ルーティング、ミドルウェア、入力検証、認証の土台
│   ├── summar-app/            # 設定、起動と終了、ヘルスチェック
│   └── summar-test/           # 利用者向けのテスト支援
├── specs/                     # Quint仕様（モジュールと同じ単位で配置）
│   ├── core/                  #   pool.qnt, deadline.qnt
│   ├── http/                  #   http1.qnt, http2.qnt, client_retry.qnt
│   ├── postgres/              #   session.qnt, cancel.qnt
│   ├── mysql/                 #   session.qnt
│   ├── redis/                 #   pipeline.qnt
│   ├── elasticsearch/         #   retry.qnt
│   └── app/                   #   shutdown.qnt
├── verification/              # 公開しない検証用コード
│   ├── conformance/           #   Quintのトレースを実装上で再生する
│   ├── fuzz/                  #   パーサのファジングと回帰コーパス
│   ├── integration/           #   実サーバーを使うテスト
│   └── benchmarks/
├── examples/                  # サンプルアプリケーション
└── docs/
    ├── adr/                   # 設計判断の記録
    ├── protocols/             # 参照したプロトコル仕様と対応範囲
    └── assurance.md           # 性質ごとの検証状況
```

### モジュールの依存関係

```mermaid
graph TD
  app[summar-app] --> server[summar-http-server]
  web[summar-web] --> json[summar-json]
  web --> http[summar-http]
  server --> http
  client[summar-http-client] --> http
  es[summar-elasticsearch] --> client
  es --> json
  pg[summar-postgres] --> sql[summar-sql]
  my[summar-mysql] --> sql
  sql --> core[summar-core]
  redis[summar-redis] --> core
  http --> core
  json --> core
```

守るべき境界は次のとおりです。

- 依存は図の矢印の向きだけとし、循環させない
- `summar-web`はサーバー実装を知らない。ハンドラはソケットなしでテストできる
- `summar-web`とDBドライバは互いに依存しない。ドライバは単体でも使える
- `summar-sql`には共通化できるものだけを置く。`COPY`や`LISTEN/NOTIFY`などの固有機能は各ドライバのAPIとして公開し、最小公倍数に押し込めない
- 内部パッケージは`exports`しない

各ドライバの内部は、**codec**（バイト列 ⇔ メッセージ）、**state machine**（I/Oを持たない状態遷移）、**transport**（ソケットと期限）の3層に分けます。codecはファジング、state machineはQuintとの突き合わせ、transportは実サーバーでのテストで検証します。この分離が検証方針の土台です。

## 対応範囲

「初期」は最初の安定版まで、「以降」はその後に検討するものです。接続先は、各製品の開発元がサポート中のバージョンを対象とします。

| 対象 | 初期 | 以降 |
|---|---|---|
| HTTPサーバー | HTTP/1.1、TLS、keep-alive、streaming、multipart、SSE、graceful shutdown | HTTP/2、WebSocket |
| HTTPクライアント | HTTP/1.1、TLS、接続プール、redirect、proxy、期限、安全な再試行 | HTTP/2 |
| JSON | RFC 8259、record / sealed interface、streaming、深さとサイズの上限 | JSON Schema |
| PostgreSQL | Protocol 3.0、TLS、SCRAM-SHA-256、拡張クエリ、prepared statement、cursor、cancel | `COPY`、`LISTEN/NOTIFY`、pipeline |
| MySQL | Protocol 4.1、TLS、`caching_sha2_password`、prepared statement、streaming | multi result set |
| Redis | RESP2 / RESP3、TLS、ACL認証、pipeline、`MULTI`、Lua、Pub/Sub | Cluster、Sentinel、Streams |
| Elasticsearch | document CRUD、search、bulk、PIT、API key認証、複数ノード | 型付きQuery DSL |
| Web | routing、middleware、入力検証、CORS、CSRF、Cookie、session、静的ファイル | OpenAPI、OIDC / JWT検証 |
| 運用 | 環境変数とファイルの設定、構造化ログ、metrics、trace context、health check | OTLP出力、定期実行 |

### Spring Bootとの対応

| Spring Boot | Summar Loom |
|---|---|
| Spring MVC + Tomcat | `summar-web` + `summar-http-server` |
| Jackson | `summar-json` |
| JdbcTemplate + HikariCP + JDBCドライバ | `summar-postgres` / `summar-mysql`（プール内蔵） |
| `@Transactional` | `db.transaction(tx -> ...)` |
| Spring Data Redis / Elasticsearch | `summar-redis` / `summar-elasticsearch` |
| RestClient | `summar-http-client` |
| Flyway / Liquibase | `summar-sql`のマイグレーション機能 |
| DIコンテナ | コンストラクタと`main` |
| `application.yml` + Actuator | `summar-app` |

## 並行処理モデル

- **リクエストごとにvirtual threadを1本使う。** virtual thread自体はプールせず、同時処理数と接続数を明示的に制限する
- **待ち行列も有限にする。** プールが空なら期限まで待ち、待機数の上限を超えたら即座に失敗させる
- **期限を伝播する。** リクエストの期限を`ScopedValue`で引き継ぎ、DBや外部HTTPの待ち時間を残り時間以内に抑える
- **キャンセルはinterruptで伝える。** I/O中に中断された接続はプールに戻さない
- **pinningを避ける。** JDK 24以降、`synchronized`による主なpinningは解消されたが、native呼び出しなどでは残るため、JFRで監視する

## Quintによる検証

### 何を「証明」するのか

QuintはJavaコードそのものではなく、**設計のモデル**を検証します。仕様の検証に通っても、実装にバグがないことの証明にはなりません。本プロジェクトは次の2段階で考えます。

1. **仕様が正しいか** — 守るべき性質がすべての状態で成り立つことを、モデル検査や証明で確かめる
2. **実装が仕様に従うか** — Quintが生成した実行トレース（ITF形式）をJavaのstate machineで再生し、各ステップの状態を比較する

2はテストであり、証明ではありません。「証明済み」とだけ書かず、性質ごとに次のレベルを`docs/assurance.md`で公開します。

| レベル | 方法 | 言えること |
|---|---|---|
| L1 シミュレーション | `quint run` | ランダムに試した範囲で反例がない |
| L2 モデル検査 | `quint verify`（TLC / Apalache） | 固定した規模で反例がない。TLCは到達可能な全状態、Apalacheは指定した手数まで |
| L3 帰納的不変条件 | `quint verify --inductive-invariant` | 固定した規模なら、手数によらず性質が成り立つ |
| L4 定理証明 | `quint verify --backend veil`（Lean） | 接続数などの規模によらず性質が成り立つ |

安定版の条件は、安全性に関わる性質がL3以上で、対応する実装がトレース再生に合格していることとします。L4は接続プールなどの中核から導入します。Veilバックエンドは本プロジェクトでは未評価のため、早期に実用性を確認します。

### 検証する性質

| 仕様 | 主な性質 |
|---|---|
| 接続プール | 同じ接続を同時に2者へ貸さない。上限を超えない。未完了の接続を再利用しない。待機者がいつかは進む |
| PostgreSQL / MySQLセッション | 応答を別のクエリに渡さない。エラー後に同期を回復するか破棄する。TLS必須時に平文へ降格しない |
| トランザクション | 終了していない接続を返却しない。commitの結果不明を成功や失敗として扱わない |
| PostgreSQLのcancel | 遅れて届いたcancelが、次の利用者のクエリを止めない |
| Redis pipeline | 要求と応答の順序が一致する。push通知を通常の応答と取り違えない |
| HTTP/1.1接続 | 前のbodyを次のリクエストとして解釈しない。1リクエストに最終レスポンスは1つ |
| HTTPクライアント / Elasticsearch | 処理済みかもしれない非冪等リクエストを自動で再送しない |
| 終了処理 | 新規受付を止めた後、処理中の仕事が終わるか期限が来るまで依存先を閉じない |

### 仕様の例

接続プールを単純化したものです。

```quint
module pool {
  pure val MAX = 2
  var idle: Set[int]            // 待機中の接続
  var leased: int -> int        // 接続 -> 借りているタスク
  var dirty: Set[int]           // クエリの完了を確認できていない接続

  val TASKS = 1.to(3)
  val CONNS = 1.to(MAX + 1)     // 上限違反を表現できるよう1つ多くする
  val open = idle.union(leased.keys())
  def without(c) = leased.keys().exclude(Set(c)).mapBy(x => leased.get(x))

  action init = all { idle' = Set(), leased' = Map(), dirty' = Set() }

  action connect(c, t) = all {
    not(c.in(open)), open.size() < MAX,
    idle' = idle, leased' = leased.put(c, t), dirty' = dirty,
  }
  action acquire(c, t) = all {
    c.in(idle),
    idle' = idle.exclude(Set(c)), leased' = leased.put(c, t), dirty' = dirty,
  }
  action use(c) = all {
    c.in(leased.keys()),
    idle' = idle, leased' = leased, dirty' = dirty.union(Set(c)),
  }
  action complete(c) = all {
    c.in(leased.keys()),
    idle' = idle, leased' = leased, dirty' = dirty.exclude(Set(c)),
  }
  action release(c) = all {     // 完了を確認できた接続だけを返却する
    c.in(leased.keys()), not(c.in(dirty)),
    idle' = idle.union(Set(c)), leased' = without(c), dirty' = dirty,
  }
  action discard(c) = all {     // 切断や中断が起きた接続は破棄する
    c.in(leased.keys()),
    idle' = idle, leased' = without(c), dirty' = dirty.exclude(Set(c)),
  }

  action step = {
    nondet c = CONNS.oneOf()
    nondet t = TASKS.oneOf()
    any { connect(c, t), acquire(c, t), use(c), complete(c), release(c), discard(c) }
  }

  val safety = and {
    idle.intersect(leased.keys()) == Set(),   // 待機中と貸出中が重ならない
    open.size() <= MAX,                       // 上限を超えない
    idle.intersect(dirty) == Set(),           // 未完了の接続を再利用しない
  }
}
```

この例は現時点でも試せます。`pool.qnt`として保存し、Node.jsとJavaがある環境で実行してください（Quint 0.35.0で確認）。

```sh
npx @informalsystems/quint@0.35.0 verify pool.qnt --backend=tlc --invariant=safety
```

`release`から条件`not(c.in(dirty))`を外すと、`safety`に違反する手順が反例として表示されます。

### Quint以外の検証

| 対象 | 方法 |
|---|---|
| HTTP、JSON、DBプロトコルのパーサ | ファジング、ラウンドトリップテスト、不正入力のコーパス |
| 値の変換（日時、数値、文字コード） | 境界値テスト、実サーバーとの往復 |
| 切断、遅延、パケット分割 | 障害を注入するproxyを挟んだテスト |
| 実サーバーとの互換性 | 対応バージョンごとの統合テスト |
| メモリ、性能 | 長時間試験、ベンチマークの回帰検出 |

## セキュリティ方針

- 証明書とホスト名の検証はデフォルトで有効。TLSを要求した接続は平文に戻さない
- HTTPの曖昧なメッセージ（`Content-Length`と`Transfer-Encoding`の併用など）は、推測せず拒否する
- ヘッダー、body、JSONの深さ、DBのメッセージ長に上限を設け、宣言された長さだけを信じてメモリを確保しない
- MySQLの`LOCAL INFILE`には応答しない
- Java標準のシリアライズを使わない。JSONから任意のクラスを生成する機能も持たない
- 認証情報とバインド値は、ログと例外メッセージに出さない
- 安定版までに、脆弱性の非公開報告窓口、修正対象バージョン、アドバイザリの公開手順を整備する
- リリースには署名とSBOMを付け、再現可能なビルドにする

依存ゼロは規約ではなくCIで守ります。`maven-enforcer-plugin`で外部のcompile / runtime依存を禁止し、`jdeps`で許可したJDKモジュール以外への参照を検出します。

## AIを使った開発の進め方

実装の多くをAIで行います。AIが書いたことを品質の根拠にも免責にもせず、次の順序で進めます。

1. **調べる** — 公開プロトコル仕様から対応範囲を決め、`docs/protocols/`に出典とともに記録する
2. **仕様を書く** — 状態遷移と守るべき性質をQuintで書く。**性質の妥当性は人がレビューする**
3. **仕様を検証する** — 反例がなくなるまで設計を直す。わざと壊した仕様で、性質が違反を検出できることも確かめる
4. **実装する** — codec、state machine、transportの順に作る
5. **突き合わせる** — トレース再生、ファジング、統合テストを通す
6. **レビューする** — 人が差分を読む。認証、TLS、パーサは特に重点的に見る

仕様と実装が食い違ったとき、テストを通すために性質を弱めてはいけません。性質を変える場合は理由をADRに残します。また、既存ドライバのソースコードは移植せず、公開仕様と実サーバーの挙動をもとに実装します。

## ロードマップ

順序は依存関係とリスクで決めています。まずPostgreSQLまでを縦に通し、開発手法が成り立つかを確かめてから横に広げます。

| 段階 | 内容 | 完了条件 |
|---|---|---|
| M0 土台 | ビルド、CI、依存検査、接続プールの仕様と実装、トレース再生の仕組み | 仕様から実装までの検証がCIで一巡する |
| M1 最小のWeb | core、json、HTTP/1.1サーバー、web、app | JSON APIのサンプルが動き、安全に終了できる |
| M2 PostgreSQL | sql、postgres、マイグレーション | CRUDのサンプルが動き、切断とcancelの試験に通る |
| M3 HTTPクライアント | http-client、elasticsearch | 再試行とノード障害の試験に通る |
| M4 データストア拡充 | redis、mysql | 対応バージョンの統合テストに通る |
| M5 安定化 | セキュリティレビュー、性能、API整理、ドキュメント | 安定版の検証条件を満たす |
| 以降 | HTTP/2、WebSocket、OIDC、Redis Clusterなど | — |

M0とM2の終わりに、検証にかかる手間と見つかった不具合を振り返り、進め方を続けるか見直すかを判断します。

## 未決事項

- **ライセンス** — 未定。決まるまで再利用の許諾はない。特許条項のあるApache License 2.0が有力候補
- **Mavenの`groupId`** — `io.github.toduq`を仮置きとする
- **recordマッピングの実装方式** — まずリフレクションで作り、性能を測ってからClass-File APIによるコード生成を検討する
- **JDKの追従方針** — 最低バージョンは25。次のLTSが出たときに引き上げるかを決める
