//! Host-driven sync rounds and realtime connects through the C ABI, against
//! a scripted loopback server that answers only when the test releases it.
//! `build-native.sh test` runs it as an integration test of the patched
//! `syncular-ffi` crate. It makes no call outside 127.0.0.1.

#![cfg(feature = "native-transport")]

use std::ffi::{CStr, CString};
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::sync::{mpsc, Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use serde_json::{json, Value};
use ssp2::model::{
    Change, Frame, LiveStatus, Message, MsgKind, Op, OpResult, PushStatus, SubStatus,
};
use syncular::{
    syncular_client_begin_close, syncular_client_close, syncular_client_command,
    syncular_client_new, syncular_client_poll_event, syncular_client_poll_headers,
    syncular_client_provide_headers, syncular_free_string, Handle,
};

/// What the server does with the request it just reported.
#[derive(Debug)]
enum Answer {
    /// Acknowledge every pushed commit (or accept the handshake).
    Ok,
    /// An in-band ERROR frame with this code.
    Refuse(&'static str),
    /// This response.
    Reply(Vec<u8>),
    /// Socket only: send a wake-up, then wait for the next answer.
    Wake,
    /// Never answer; hold the connection open.
    Hang,
    /// Handshake only: answer 503.
    Reject,
}

/// A request the server received: `"http"`, `"ws"` or `"handshake"`, and the
/// ids of the commits it pushed.
#[derive(Debug, PartialEq)]
struct Seen(&'static str, Vec<String>);

struct Server {
    address: SocketAddr,
    seen: mpsc::Receiver<Seen>,
    answers: mpsc::Sender<Answer>,
    upgrades: mpsc::Sender<Answer>,
    deltas: mpsc::Sender<Vec<u8>>,
}

/// What the test queued for the server's connections.
#[derive(Clone)]
struct Script {
    answers: Answers,
    upgrades: Answers,
    deltas: Arc<Mutex<mpsc::Receiver<Vec<u8>>>>,
}

impl Server {
    fn start() -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let (seen_tx, seen) = mpsc::channel();
        let (answers, answers_rx) = mpsc::channel();
        let (upgrades, upgrades_rx) = mpsc::channel();
        let (deltas, deltas_rx) = mpsc::channel();
        let script = Script {
            answers: Arc::new(Mutex::new(answers_rx)),
            upgrades: Arc::new(Mutex::new(upgrades_rx)),
            deltas: Arc::new(Mutex::new(deltas_rx)),
        };
        std::thread::spawn(move || {
            for socket in listener.incoming() {
                let Ok(socket) = socket else { return };
                let (seen, script) = (seen_tx.clone(), script.clone());
                std::thread::spawn(move || serve(socket, seen, script));
            }
        });
        Server {
            address,
            seen,
            answers,
            upgrades,
            deltas,
        }
    }

    /// Answer the next round request.
    fn answer(&self, answer: Answer) {
        self.answers.send(answer).unwrap();
    }

    /// Answer the next handshake.
    fn upgrade(&self, answer: Answer) {
        self.upgrades.send(answer).unwrap();
    }

    /// Send this delta on the idle socket.
    fn push(&self, delta: Vec<u8>) {
        self.deltas.send(delta).unwrap();
    }

    /// The next request, which the server now holds until it is answered.
    fn next(&self) -> Seen {
        self.seen
            .recv_timeout(Duration::from_secs(10))
            .expect("the server received a request")
    }

    fn idle(&self) -> bool {
        self.seen.recv_timeout(Duration::from_millis(200)).is_err()
    }
}

fn commits(request: &[u8]) -> Vec<String> {
    ssp2::decode_message(request)
        .expect("a request decodes")
        .frames
        .into_iter()
        .filter_map(|frame| match frame {
            Frame::PushCommit {
                client_commit_id, ..
            } => Some(client_commit_id),
            _ => None,
        })
        .collect()
}

fn response(commits: &[String], refusal: Option<&str>) -> Vec<u8> {
    let mut frames = vec![Frame::RespHeader {
        required_schema_version: None,
        latest_schema_version: None,
        log_epoch: "epoch-1".into(),
        reset_required: false,
    }];
    match refusal {
        Some(code) => frames.push(Frame::Error {
            code: code.into(),
            message: "refused".into(),
            category: "auth".into(),
            retryable: true,
            recommended_action: String::new(),
            details: None,
        }),
        None => frames.extend(
            commits
                .iter()
                .enumerate()
                .map(|(index, id)| Frame::PushResult {
                    client_commit_id: id.clone(),
                    status: PushStatus::Applied,
                    commit_seq: Some(index as i64 + 1),
                    results: vec![OpResult::Applied { op_index: 0 }],
                }),
        ),
    }
    ssp2::encode_message(&Message {
        wire_version: ssp2::decode::WIRE_VERSION,
        msg_kind: MsgKind::Response,
        frames,
    })
}

type Answers = Arc<Mutex<mpsc::Receiver<Answer>>>;

/// The next answer, or `None` once the test dropped its server. A request
/// held this long is answered, so a client that waits for the network under
/// its owner fails its test instead of hanging it.
fn answer(answers: &Answers) -> Option<Answer> {
    match answers.lock().unwrap().recv_timeout(Duration::from_secs(5)) {
        Ok(answer) => Some(answer),
        Err(mpsc::RecvTimeoutError::Timeout) => Some(Answer::Ok),
        Err(mpsc::RecvTimeoutError::Disconnected) => None,
    }
}

fn hold(mut socket: impl Read) {
    while socket.read(&mut [0u8; 64]).is_ok_and(|read| read > 0) {}
}

fn serve(mut socket: TcpStream, seen: mpsc::Sender<Seen>, script: Script) {
    let Script {
        answers,
        upgrades,
        deltas,
    } = script;
    let mut first = [0u8; 4];
    if socket.peek(&mut first).is_err() {
        return;
    }
    if &first == b"GET " {
        let _ = seen.send(Seen("handshake", Vec::new()));
        match answer(&upgrades) {
            Some(Answer::Ok) => {}
            Some(Answer::Reject) => {
                let _ = socket.write_all(
                    b"HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
                );
                return;
            }
            _ => return hold(socket),
        }
        let Ok(mut ws) = tungstenite::accept(socket) else {
            return;
        };
        // A short read wait lets the idle socket send the queued deltas.
        let _ = ws
            .get_ref()
            .set_read_timeout(Some(Duration::from_millis(20)));
        let mut scanner = ssp2::MessageStreamScanner::new();
        loop {
            let frame = match ws.read() {
                Ok(tungstenite::Message::Binary(frame)) => frame,
                Err(tungstenite::Error::Io(error))
                    if matches!(
                        error.kind(),
                        std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut
                    ) =>
                {
                    while let Ok(delta) = deltas.lock().unwrap().try_recv() {
                        let mut tagged = vec![syncular_client::REALTIME_TAG_DELTA];
                        tagged.extend(delta);
                        let _ = ws.send(tungstenite::Message::Binary(tagged.into()));
                    }
                    continue;
                }
                Ok(tungstenite::Message::Close(_)) | Err(_) => return,
                Ok(_) => continue,
            };
            let Ok(Some(done)) = scanner.push(&frame[1..]) else {
                continue;
            };
            scanner = ssp2::MessageStreamScanner::new();
            let commits = commits(&done.message);
            let _ = seen.send(Seen("ws", commits.clone()));
            loop {
                let reply = match answer(&answers) {
                    Some(Answer::Ok) => response(&commits, None),
                    Some(Answer::Refuse(code)) => response(&commits, Some(code)),
                    Some(Answer::Reply(reply)) => reply,
                    Some(Answer::Wake) => {
                        let wake = json!({"event": "sync", "data": {"cursor": 1,
                            "requiresPull": true, "reason": "catchup-required", "timestamp": 1}});
                        let _ = ws.send(tungstenite::Message::Text(wake.to_string().into()));
                        continue;
                    }
                    Some(Answer::Hang) => break,
                    _ => return,
                };
                let mut tagged = vec![syncular_client::REALTIME_TAG_ROUND];
                tagged.extend(reply);
                let _ = ws.send(tungstenite::Message::Binary(tagged.into()));
                break;
            }
        }
    }
    let mut head = Vec::new();
    while !head.ends_with(b"\r\n\r\n") {
        let mut byte = [0];
        if socket.read_exact(&mut byte).is_err() {
            return;
        }
        head.push(byte[0]);
    }
    let length = String::from_utf8(head)
        .unwrap()
        .lines()
        .find_map(|line| {
            let (name, value) = line.split_once(':')?;
            name.eq_ignore_ascii_case("content-length")
                .then(|| value.trim().parse::<usize>().unwrap())
        })
        .unwrap_or(0);
    let mut request = vec![0; length];
    if socket.read_exact(&mut request).is_err() {
        return;
    }
    let commits = commits(&request);
    let _ = seen.send(Seen("http", commits.clone()));
    let body = match answer(&answers) {
        Some(Answer::Ok) => response(&commits, None),
        Some(Answer::Refuse(code)) => response(&commits, Some(code)),
        Some(Answer::Reply(reply)) => reply,
        _ => return hold(socket),
    };
    let _ = write!(
        socket,
        "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.syncular.sync.v2\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    let _ = socket.write_all(&body);
}

fn schema() -> Value {
    json!({"version": 1, "tables": [{
        "name": "todo", "primaryKey": "id",
        "columns": [
            {"name": "id", "type": "string", "nullable": false},
            {"name": "list_id", "type": "string", "nullable": false},
            {"name": "title", "type": "string", "nullable": false},
            {"name": "done", "type": "boolean", "nullable": false}
        ],
        "scopes": [{"pattern": "list:{list_id}"}]
    }]})
}

/// One command through the C ABI: the whole `{"result"|"error"}` reply.
fn call(handle: usize, method: &str, params: Value) -> Value {
    let command = CString::new(json!({"method": method, "params": params}).to_string()).unwrap();
    let reply = syncular_client_command(handle as *mut Handle, command.as_ptr());
    assert!(!reply.is_null(), "{method} returned null");
    let text = unsafe { CStr::from_ptr(reply) }
        .to_str()
        .unwrap()
        .to_owned();
    syncular_free_string(reply);
    serde_json::from_str(&text).unwrap()
}

struct Client {
    handle: usize,
    headers: Option<JoinHandle<()>>,
    /// The `target` of every header question the transport asked.
    asked: Arc<Mutex<Vec<String>>>,
}

impl Client {
    fn open(server: &Server, request_ms: u64, round_ms: u64) -> Self {
        let config = CString::new(
            json!({
                "baseUrl": format!("http://{}", server.address),
                "requestTimeoutMs": request_ms,
                "roundDeadlineMs": round_ms,
            })
            .to_string(),
        )
        .unwrap();
        let handle = syncular_client_new(config.as_ptr()) as usize;
        assert_ne!(handle, 0);
        let asked = Arc::new(Mutex::new(Vec::new()));
        let targets = asked.clone();
        let headers = std::thread::spawn(move || loop {
            let question = syncular_client_poll_headers(handle as *mut Handle, -1);
            if question.is_null() {
                return;
            }
            let text = unsafe { CStr::from_ptr(question) }
                .to_str()
                .unwrap()
                .to_owned();
            syncular_free_string(question);
            let question: Value = serde_json::from_str(&text).unwrap();
            targets
                .lock()
                .unwrap()
                .push(question["target"].as_str().unwrap().to_owned());
            let answer = CString::new("{}").unwrap();
            syncular_free_string(syncular_client_provide_headers(
                handle as *mut Handle,
                question["requestId"].as_u64().unwrap(),
                answer.as_ptr(),
            ));
        });
        let client = Client {
            handle,
            headers: Some(headers),
            asked,
        };
        client.ok("create", json!({"clientId": "split", "schema": schema()}));
        client.ok("subscribe", json!({"scopes": {"list_id": "l1"}}));
        client
    }

    /// A command that must succeed: its `result`.
    fn ok(&self, method: &str, params: Value) -> Value {
        let mut reply = call(self.handle, method, params);
        assert!(reply.get("error").is_none(), "{method}: {reply}");
        reply["result"].take()
    }

    /// A command that must fail: its error code.
    fn refused(&self, method: &str, params: Value) -> String {
        let reply = call(self.handle, method, params);
        reply["error"]["code"]
            .as_str()
            .unwrap_or_else(|| panic!("{method} must fail: {reply}"))
            .to_owned()
    }

    /// An upsert; returns its commit id.
    fn mutate(&self, id: &str) -> String {
        self.ok(
            "mutate",
            json!({"mutations": [{"op": "upsert", "table": "todo",
                "values": {"id": id, "list_id": "l1", "title": id, "done": false}}]}),
        )["clientCommitId"]
            .as_str()
            .unwrap()
            .to_owned()
    }

    fn rows(&self) -> usize {
        self.ok("readRows", json!({"table": "todo"}))["rows"]
            .as_array()
            .unwrap()
            .len()
    }

    fn pending(&self) -> Vec<String> {
        self.ok("pendingCommitIds", Value::Null)["ids"]
            .as_array()
            .unwrap()
            .iter()
            .map(|id| id.as_str().unwrap().to_owned())
            .collect()
    }

    fn realtime(&self) -> String {
        self.ok("diagnosticsSnapshot", json!({}))["host"]["realtime"]
            .as_str()
            .unwrap()
            .to_owned()
    }

    fn attempts(&self) -> u64 {
        self.ok("diagnosticsSnapshot", json!({}))["lastRound"]["attempt"]
            .as_u64()
            .unwrap_or(0)
    }

    /// `type`, or `type:kind` for a sync intent, of every queued event.
    fn events(&self) -> Vec<String> {
        let mut kinds = Vec::new();
        loop {
            let event = syncular_client_poll_event(self.handle as *mut Handle, 0);
            if event.is_null() {
                return kinds;
            }
            let text = unsafe { CStr::from_ptr(event) }
                .to_str()
                .unwrap()
                .to_owned();
            syncular_free_string(event);
            let event: Value = serde_json::from_str(&text).unwrap();
            let kind = event["type"].as_str().unwrap();
            kinds.push(match event["intent"]["kind"].as_str() {
                Some(intent) => format!("{kind}:{intent}"),
                None => kind.to_owned(),
            });
        }
    }

    /// Wait for an event of this type without issuing a command.
    fn await_event(&self, kind: &str) {
        let deadline = Instant::now() + Duration::from_secs(5);
        while Instant::now() < deadline {
            let event = syncular_client_poll_event(self.handle as *mut Handle, 100);
            if event.is_null() {
                continue;
            }
            let text = unsafe { CStr::from_ptr(event) }
                .to_str()
                .unwrap()
                .to_owned();
            syncular_free_string(event);
            if serde_json::from_str::<Value>(&text).unwrap()["type"] == kind {
                return;
            }
        }
        panic!("no {kind} event arrived");
    }

    fn prepare(&self) -> Value {
        let prepared = self.ok("prepareSyncRound", json!({}));
        assert!(prepared["round"].is_string(), "a round starts: {prepared}");
        prepared
    }

    /// The network step on another thread, as the host's I/O executor runs it.
    fn exchange(&self, method: &'static str, token: &Value) -> JoinHandle<Value> {
        let (handle, token) = (self.handle, token.clone());
        std::thread::spawn(move || call(handle, method, token))
    }

    /// A whole round the server answers at once; returns its outcome.
    fn round(&self, server: &Server) -> Value {
        let token = json!({"round": self.prepare()["round"]});
        server.answer(Answer::Ok);
        self.ok("exchangeSyncRound", token.clone());
        self.ok("applySyncRound", token)["outcome"].take()
    }

    /// A whole handshake the server accepts.
    fn connect(&self, server: &Server) {
        let prepared = self.ok("prepareRealtimeConnect", json!({}));
        let token = json!({"connect": prepared["connect"]});
        server.upgrade(Answer::Ok);
        self.ok("exchangeRealtimeConnect", token.clone());
        assert_eq!(
            self.ok("applyRealtimeConnect", token),
            json!({"connected": true})
        );
        assert_eq!(server.next().0, "handshake");
    }
}

impl Drop for Client {
    fn drop(&mut self) {
        syncular_client_begin_close(self.handle as *mut Handle);
        if let Some(headers) = self.headers.take() {
            let _ = headers.join();
        }
        syncular_client_close(self.handle as *mut Handle);
    }
}

/// A client whose first round bound the log epoch: an epoch-less request
/// withholds the outbox (SPEC 2.1).
fn synced(server: &Server) -> Client {
    let client = Client::open(server, 5000, 8000);
    assert_eq!(client.round(server)["ok"], true);
    assert_eq!(server.next(), Seen("http", Vec::new()));
    client
}

fn finished(exchange: &JoinHandle<Value>) -> bool {
    std::thread::sleep(Duration::from_millis(150));
    exchange.is_finished()
}

/// While the server holds a round's reply, the owner reads and writes at
/// once. Nothing of the reply applies until the owner asks, and the next
/// round pushes exactly the commit made meanwhile.
fn local_work_proceeds_during_a_round(realtime: bool) {
    let server = Server::start();
    let client = synced(&server);
    if realtime {
        client.connect(&server);
    }
    let kind = if realtime { "ws" } else { "http" };
    let first = client.mutate("t1");
    client.events();

    let prepared = client.prepare();
    assert_eq!(prepared["realtime"], realtime);
    let token = json!({"round": prepared["round"]});
    let exchange = client.exchange("exchangeSyncRound", &token);
    assert_eq!(server.next(), Seen(kind, vec![first.clone()]));
    if realtime {
        server.answer(Answer::Wake);
    }

    // The reply is held: the owner's local work does not wait for it.
    let started = Instant::now();
    assert_eq!(client.rows(), 1);
    let second = client.mutate("t2");
    assert_eq!(client.rows(), 2);
    client.ok("drainRealtime", json!({}));
    assert!(started.elapsed() < Duration::from_secs(1));
    assert!(!finished(&exchange), "the exchange waits for the reply");
    // One round at a time, also for the blocking command.
    assert_eq!(
        client.ok("prepareSyncRound", json!({}))["outcome"]["errorCode"],
        "client.round_in_progress"
    );
    assert_eq!(
        client.ok("sync", json!({}))["errorCode"],
        "client.round_in_progress"
    );
    assert_eq!(
        client.refused("applySyncRound", token.clone()),
        "client.round_in_progress"
    );
    let attempts = client.attempts();
    let during = client.events();

    server.answer(Answer::Ok);
    assert_eq!(exchange.join().unwrap()["result"], token);
    // Exchanged, not applied: the owner may be between a read and a write.
    assert_eq!(client.pending(), [first.clone(), second.clone()]);
    assert_eq!(client.attempts(), attempts);
    client.ok("drainRealtime", json!({}));
    let exchanged = client.events();
    assert!(
        !exchanged.contains(&"sync-intent:interactive".to_owned()),
        "traffic received during the round waits for its reply: {exchanged:?}"
    );

    let outcome = client.ok("applySyncRound", token.clone())["outcome"].take();
    assert_eq!(outcome["ok"], true, "{outcome}");
    assert_eq!(outcome["report"]["pushed"], 1, "{outcome}");
    assert_eq!(client.pending(), std::slice::from_ref(&second));
    assert_eq!(client.attempts(), attempts + 1);
    assert_eq!(client.rows(), 2);
    if realtime {
        assert!(during.contains(&"realtime-wake".to_owned()), "{during:?}");
        let applied = client.events();
        assert!(
            applied.contains(&"sync-intent:interactive".to_owned()),
            "apply drains the wake-up received during the round: {applied:?}"
        );
    }
    // The token is spent.
    assert_eq!(
        client.ok("applySyncRound", token.clone())["outcome"]["errorCode"],
        "client.round_cancelled"
    );
    assert_eq!(
        client.ok("cancelSyncRound", token),
        json!({"cancelled": false})
    );

    assert_eq!(client.round(&server)["report"]["pushed"], 1);
    assert_eq!(server.next(), Seen(kind, vec![second]));
    assert!(client.pending().is_empty());
}

#[test]
fn local_work_proceeds_during_an_http_round() {
    local_work_proceeds_during_a_round(false);
}

#[test]
fn local_work_proceeds_during_a_socket_round() {
    local_work_proceeds_during_a_round(true);
}

/// A failed exchange is not an error: apply reports the failure, and the
/// commit it carried is pushed again by the next round.
#[test]
fn a_failed_exchange_is_reported_by_apply() {
    let server = Server::start();
    let client = Client::open(&server, 400, 8000);
    assert_eq!(client.round(&server)["ok"], true);
    server.next();
    let commit = client.mutate("t1");

    let token = json!({"round": client.prepare()["round"]});
    server.answer(Answer::Hang);
    assert_eq!(client.ok("exchangeSyncRound", token.clone()), token);
    assert_eq!(server.next(), Seen("http", vec![commit.clone()]));
    assert_eq!(
        client.refused("exchangeSyncRound", token.clone()),
        "client.round_in_progress",
        "an exchange runs once"
    );
    let outcome = client.ok("applySyncRound", token.clone())["outcome"].take();
    assert_eq!(outcome["ok"], false, "{outcome}");
    assert_eq!(outcome["errorCode"], "transport.timeout", "{outcome}");
    assert_eq!(outcome["details"]["causeKind"], "timeout", "{outcome}");
    assert_eq!(
        client.ok("cancelSyncRound", json!({})),
        json!({"cancelled": false}),
        "apply left nothing retained"
    );
    assert_eq!(client.pending(), std::slice::from_ref(&commit));

    assert_eq!(client.round(&server)["report"]["pushed"], 1);
    assert_eq!(server.next(), Seen("http", vec![commit]));
}

/// A cancelled token never reaches the network, and a token cancelled while
/// its exchange is on the network drops that exchange's result.
#[test]
fn a_cancelled_round_leaves_its_commits_for_the_next() {
    let server = Server::start();
    let client = synced(&server);
    let commit = client.mutate("t1");

    let token = json!({"round": client.prepare()["round"]});
    assert_eq!(
        client.ok("cancelSyncRound", token.clone()),
        json!({"cancelled": true})
    );
    assert_eq!(client.ok("exchangeSyncRound", token.clone()), token);
    assert!(server.idle(), "a cancelled token sends nothing");
    assert_eq!(
        client.ok("applySyncRound", token)["outcome"]["errorCode"],
        "client.round_cancelled"
    );

    let cancelled = json!({"round": client.prepare()["round"]});
    let exchange = client.exchange("exchangeSyncRound", &cancelled);
    assert_eq!(server.next(), Seen("http", vec![commit.clone()]));
    assert_eq!(
        client.ok("cancelSyncRound", json!({})),
        json!({"cancelled": true})
    );
    // The owner may prepare the next round at once; its exchange waits for
    // the I/O executor the cancelled exchange still occupies.
    let next = json!({"round": client.prepare()["round"]});
    assert_ne!(next, cancelled);
    assert_eq!(
        client.refused("exchangeSyncRound", next.clone()),
        "client.round_in_progress"
    );
    server.answer(Answer::Ok);
    assert_eq!(exchange.join().unwrap()["result"], cancelled);
    assert_eq!(
        client.ok("applySyncRound", cancelled)["outcome"]["errorCode"],
        "client.round_cancelled"
    );
    assert_eq!(
        client.pending(),
        std::slice::from_ref(&commit),
        "the dropped reply acknowledged nothing"
    );

    server.answer(Answer::Ok);
    client.ok("exchangeSyncRound", next.clone());
    assert_eq!(
        client.ok("applySyncRound", next)["outcome"]["report"]["pushed"],
        1
    );
    assert_eq!(server.next(), Seen("http", vec![commit]));
    assert!(client.pending().is_empty());
}

/// `disconnectRealtime` ends a socket round on the network at once and
/// releases its token; the next round rides HTTP.
#[test]
fn disconnect_ends_a_socket_round_on_the_network() {
    let server = Server::start();
    let client = synced(&server);
    client.connect(&server);
    let commit = client.mutate("t1");

    let token = json!({"round": client.prepare()["round"]});
    let exchange = client.exchange("exchangeSyncRound", &token);
    assert_eq!(server.next(), Seen("ws", vec![commit.clone()]));
    server.answer(Answer::Hang);
    let started = Instant::now();
    client.ok("disconnectRealtime", json!({}));
    assert_eq!(exchange.join().unwrap()["result"], token);
    assert!(started.elapsed() < Duration::from_secs(2));
    assert_eq!(
        client.ok("applySyncRound", token)["outcome"]["errorCode"],
        "client.round_cancelled"
    );
    assert_eq!(client.realtime(), "disconnected");

    assert_eq!(client.round(&server)["report"]["pushed"], 1);
    assert_eq!(server.next(), Seen("http", vec![commit]));
}

/// Tokens are checked, and a client that cannot sync answers a prepare as
/// it answers `sync`.
#[test]
fn misuse_is_refused_without_changing_state() {
    let config = CString::new("{}").unwrap();
    let bare = syncular_client_new(config.as_ptr()) as usize;
    for method in ["prepareSyncRound", "prepareRealtimeConnect"] {
        let reply = call(bare, method, json!({}));
        assert_eq!(reply["error"]["code"], "client.failed", "{method}: {reply}");
    }
    syncular_client_close(bare as *mut Handle);

    let server = Server::start();
    let client = synced(&server);
    for method in [
        "exchangeSyncRound",
        "applySyncRound",
        "exchangeRealtimeConnect",
        "applyRealtimeConnect",
    ] {
        assert_eq!(client.refused(method, json!({})), "sync.invalid_request");
    }
    assert_eq!(
        client.refused("cancelSyncRound", json!({"round": 1})),
        "sync.invalid_request"
    );
    // An unknown token is a released one.
    let unknown = json!({"round": "0", "connect": "0"});
    assert_eq!(
        client.ok("exchangeSyncRound", unknown.clone())["round"],
        "0"
    );
    assert_eq!(
        client.ok("applySyncRound", unknown.clone())["outcome"]["errorCode"],
        "client.round_cancelled"
    );
    assert_eq!(
        client.ok("exchangeRealtimeConnect", unknown.clone())["connect"],
        "0"
    );
    assert_eq!(
        client.ok("applyRealtimeConnect", unknown)["errorCode"],
        "client.connect_cancelled"
    );
    assert!(server.idle());

    // An abandoned token holds later rounds until it is cancelled.
    client.prepare();
    assert_eq!(
        client.ok("prepareSyncRound", json!({}))["outcome"]["errorCode"],
        "client.round_in_progress"
    );
    assert_eq!(
        client.ok("cancelSyncRound", json!({})),
        json!({"cancelled": true})
    );
    assert_eq!(client.round(&server)["ok"], true);
}

/// Closing does not wait out a socket round, and waits for an HTTP exchange
/// instead of freeing the handle under it.
#[test]
fn close_ends_or_awaits_the_exchange_on_the_network() {
    let server = Server::start();
    let client = synced(&server);
    client.connect(&server);
    let token = json!({"round": client.prepare()["round"]});
    let exchange = client.exchange("exchangeSyncRound", &token);
    server.next();
    server.answer(Answer::Hang);
    let started = Instant::now();
    drop(client);
    assert_eq!(exchange.join().unwrap()["result"], token);
    assert!(
        started.elapsed() < Duration::from_secs(2),
        "begin_close ends the socket round"
    );

    let client = Client::open(&server, 600, 8000);
    let token = json!({"round": client.prepare()["round"]});
    let exchange = client.exchange("exchangeSyncRound", &token);
    server.next();
    server.answer(Answer::Hang);
    let started = Instant::now();
    drop(client);
    assert!(exchange.is_finished(), "close returned after the exchange");
    assert_eq!(exchange.join().unwrap()["result"], token);
    assert!(started.elapsed() >= Duration::from_millis(300));
}

/// The handshake waits on the I/O executor while the owner works, and its
/// socket carries the next round.
#[test]
fn the_handshake_runs_off_the_owner() {
    let server = Server::start();
    let client = synced(&server);
    assert_eq!(client.prepare()["realtime"], false);
    client.ok("cancelSyncRound", json!({}));

    let prepared = client.ok("prepareRealtimeConnect", json!({}));
    let token = json!({"connect": prepared["connect"]});
    assert!(token["connect"].is_string(), "{prepared}");
    assert_eq!(
        client.refused("prepareRealtimeConnect", json!({})),
        "client.round_in_progress"
    );
    let exchange = client.exchange("exchangeRealtimeConnect", &token);
    assert_eq!(server.next().0, "handshake");
    // The upgrade is held: local work and a whole HTTP round proceed.
    let commit = client.mutate("t1");
    assert_eq!(client.rows(), 1);
    assert_eq!(client.round(&server)["report"]["pushed"], 1);
    assert_eq!(server.next(), Seen("http", vec![commit]));
    assert_eq!(
        client.refused("applyRealtimeConnect", token.clone()),
        "client.round_in_progress"
    );
    assert!(!finished(&exchange));
    assert_eq!(client.realtime(), "disconnected");

    server.upgrade(Answer::Ok);
    assert_eq!(exchange.join().unwrap()["result"], token);
    assert_eq!(
        client.realtime(),
        "disconnected",
        "connected only once applied"
    );
    assert_eq!(
        client.ok("applyRealtimeConnect", token.clone()),
        json!({"connected": true})
    );
    assert_eq!(client.realtime(), "connected");
    assert_eq!(
        client.ok("prepareRealtimeConnect", json!({})),
        json!({"connected": true})
    );
    assert_eq!(
        client.ok("applyRealtimeConnect", token)["errorCode"],
        "client.connect_cancelled"
    );

    let second = client.mutate("t2");
    assert_eq!(client.prepare()["realtime"], true);
    client.ok("cancelSyncRound", json!({}));
    assert_eq!(client.round(&server)["report"]["pushed"], 1);
    assert_eq!(server.next(), Seen("ws", vec![second]));
    assert!(client
        .asked
        .lock()
        .unwrap()
        .contains(&"realtime".to_owned()));
}

/// A refused handshake is a structured result, and a cancelled one closes
/// the socket it opened.
#[test]
fn a_failed_or_cancelled_handshake_leaves_nothing_connected() {
    let server = Server::start();
    let client = synced(&server);

    let prepared = client.ok("prepareRealtimeConnect", json!({}));
    let token = json!({"connect": prepared["connect"]});
    server.upgrade(Answer::Reject);
    assert_eq!(client.ok("exchangeRealtimeConnect", token.clone()), token);
    assert_eq!(server.next().0, "handshake");
    let refused = client.ok("applyRealtimeConnect", token);
    assert_eq!(refused["connected"], false, "{refused}");
    assert_eq!(refused["errorCode"], "transport.failed", "{refused}");
    assert_eq!(refused["details"]["causeKind"], "status", "{refused}");
    assert_eq!(refused["details"]["httpStatus"], 503, "{refused}");
    assert_eq!(client.realtime(), "refused");

    let prepared = client.ok("prepareRealtimeConnect", json!({}));
    let token = json!({"connect": prepared["connect"]});
    server.upgrade(Answer::Ok);
    client.ok("exchangeRealtimeConnect", token.clone());
    assert_eq!(server.next().0, "handshake");
    assert_eq!(
        client.ok("cancelRealtimeConnect", token.clone()),
        json!({"cancelled": true})
    );
    assert_eq!(
        client.ok("applyRealtimeConnect", token)["errorCode"],
        "client.connect_cancelled"
    );
    assert_eq!(client.realtime(), "refused");
    assert_eq!(client.prepare()["realtime"], false);
    client.ok("cancelSyncRound", json!({}));

    // The blocking commands still work beside the split ones.
    server.upgrade(Answer::Ok);
    client.ok("connectRealtime", json!({}));
    assert_eq!(server.next().0, "handshake");
    server.answer(Answer::Ok);
    assert_eq!(client.ok("sync", json!({}))["ok"], true);
    assert_eq!(server.next().0, "ws");
}

/// The server refuses a socket whose upgrade credential expired with an
/// in-band `sync.auth_required`. The socket stays connected and every later
/// round rides it, so the host disconnects, retries over HTTP (which asks
/// for fresh headers), and reconnects with a fresh handshake.
#[test]
fn an_expired_socket_recovers_by_disconnect_retry_and_reconnect() {
    let server = Server::start();
    let client = synced(&server);
    client.connect(&server);
    let commit = client.mutate("t1");

    for _ in 0..2 {
        let token = json!({"round": client.prepare()["round"]});
        server.answer(Answer::Refuse("sync.auth_required"));
        client.ok("exchangeSyncRound", token.clone());
        let outcome = client.ok("applySyncRound", token)["outcome"].take();
        assert_eq!(outcome["errorCode"], "sync.auth_required", "{outcome}");
        assert_eq!(server.next(), Seen("ws", vec![commit.clone()]));
        // Nothing reconnects by itself: the refused socket stays in use.
        assert_eq!(client.realtime(), "connected");
        assert_eq!(
            client.ok("prepareRealtimeConnect", json!({})),
            json!({"connected": true})
        );
    }
    assert_eq!(client.pending(), std::slice::from_ref(&commit));

    client.ok("disconnectRealtime", json!({}));
    client.asked.lock().unwrap().clear();
    assert_eq!(client.round(&server)["report"]["pushed"], 1);
    assert_eq!(server.next(), Seen("http", vec![commit]));
    assert_eq!(
        *client.asked.lock().unwrap(),
        ["sync"],
        "the retry asks for headers"
    );
    assert!(client.pending().is_empty());

    client.connect(&server);
    assert_eq!(*client.asked.lock().unwrap(), ["sync", "realtime"]);
    let next = client.mutate("t2");
    assert_eq!(client.round(&server)["report"]["pushed"], 1);
    assert_eq!(server.next(), Seen("ws", vec![next]));
}

/// A socket round the server never answers ends at the round deadline and
/// loses the socket. The next round rides HTTP, and a new handshake replaces
/// the lost socket.
#[test]
fn a_silent_socket_round_recovers_over_http_and_reconnects() {
    let server = Server::start();
    let client = Client::open(&server, 5000, 600);
    assert_eq!(client.round(&server)["ok"], true);
    server.next();
    client.connect(&server);
    let commit = client.mutate("t1");

    let token = json!({"round": client.prepare()["round"]});
    server.answer(Answer::Hang);
    let started = Instant::now();
    client.ok("exchangeSyncRound", token.clone());
    assert!(started.elapsed() >= Duration::from_millis(600));
    assert_eq!(server.next(), Seen("ws", vec![commit.clone()]));
    let outcome = client.ok("applySyncRound", token)["outcome"].take();
    assert_eq!(outcome["errorCode"], "transport.timeout", "{outcome}");
    assert_eq!(
        outcome["details"]["causeKind"], "round_deadline",
        "{outcome}"
    );
    assert_eq!(client.realtime(), "lost");

    assert_eq!(client.prepare()["realtime"], false);
    client.ok("cancelSyncRound", json!({}));
    assert_eq!(client.round(&server)["report"]["pushed"], 1);
    assert_eq!(server.next(), Seen("http", vec![commit]));

    client.connect(&server);
    assert_eq!(client.realtime(), "connected");
    let next = client.mutate("t2");
    assert_eq!(client.round(&server)["report"]["pushed"], 1);
    assert_eq!(server.next(), Seen("ws", vec![next]));
}

/// A response with these frames after its header.
fn sections(reset_required: bool, frames: Vec<Frame>) -> Vec<u8> {
    let mut all = vec![Frame::RespHeader {
        required_schema_version: None,
        latest_schema_version: None,
        log_epoch: "epoch-1".into(),
        reset_required,
    }];
    all.extend(frames);
    ssp2::encode_message(&Message {
        wire_version: ssp2::decode::WIRE_VERSION,
        msg_kind: MsgKind::Response,
        frames: all,
    })
}

fn live(through_seq: i64, commits: Vec<Frame>) -> Vec<Frame> {
    let mut frames = vec![Frame::LiveStart {
        status: LiveStatus::Active,
        reason_code: String::new(),
    }];
    frames.extend(commits);
    frames.push(Frame::LiveEnd {
        through_seq,
        echo_digest: Some([7; 32]),
    });
    frames
}

/// The round reply that makes the subscribed unit live at cursor 0.
fn bootstrap() -> Vec<u8> {
    let schema = syncular_client::parse_schema_json(&schema()).unwrap();
    let mut frames = vec![
        Frame::SubStart {
            id: ssp2::registration::unit_id(&[("list_id".to_owned(), "l1".to_owned())]),
            status: SubStatus::Active,
            reason_code: String::new(),
            bootstrap: true,
            fenced: vec![],
        },
        Frame::SegmentInline {
            payload: ssp2::segment::encode_rows_segment(&ssp2::segment::RowsSegment {
                table: "todo".to_owned(),
                schema_version: 1,
                columns: schema.table("todo").unwrap().wire_columns.clone(),
                blocks: Vec::new(),
            }),
        },
        Frame::SubEnd {
            next_cursor: 0,
            bootstrap_state: None,
        },
    ];
    frames.extend(live(0, vec![]));
    sections(false, frames)
}

/// The delta of server commit `seq`, which inserts row `id`.
fn delta(seq: i64, id: &str) -> Vec<u8> {
    let schema = syncular_client::parse_schema_json(&schema()).unwrap();
    let row = syncular_client::values::encode_row_json(
        schema.table("todo").unwrap(),
        id,
        &serde_json::Map::from_iter([
            ("id".to_owned(), json!(id)),
            ("list_id".to_owned(), json!("l1")),
            ("title".to_owned(), json!("from a delta")),
            ("done".to_owned(), json!(false)),
        ]),
        &Default::default(),
    )
    .unwrap();
    sections(
        false,
        live(
            seq,
            vec![Frame::Commit {
                commit_seq: seq,
                actor_id: "writer".to_owned(),
                created_at_ms: 1,
                tables: vec!["todo".to_owned()],
                changes: vec![Change {
                    table_index: 0,
                    row_id: id.to_owned(),
                    op: Op::Upsert,
                    row_version: seq,
                    scopes: vec![("list_id".to_owned(), "l1".to_owned())],
                    row: Some(row),
                }],
            }],
        ),
    )
}

/// A delta buffered before the owner's local work is not applied between
/// that work's commands: a host that drives its rounds receives it only
/// from the commands that apply server state.
#[test]
fn buffered_realtime_traffic_waits_for_the_owner() {
    let server = Server::start();
    let client = Client::open(&server, 5000, 8000);
    client.connect(&server);
    // The first round adopts the log epoch; the second makes the unit live.
    for reply in [sections(true, vec![]), bootstrap()] {
        let token = json!({"round": client.prepare()["round"]});
        server.answer(Answer::Reply(reply));
        client.ok("exchangeSyncRound", token.clone());
        let outcome = client.ok("applySyncRound", token)["outcome"].take();
        assert_eq!(outcome["ok"], true, "{outcome}");
        assert_eq!(server.next().0, "ws");
    }
    client.events();

    server.push(delta(1, "t1"));
    client.await_event("realtime-wake");
    // The owner's unit of local work: nothing lands between its commands.
    assert_eq!(client.rows(), 0);
    let commit = client.mutate("t2");
    assert_eq!(client.rows(), 1, "the buffered delta is not applied yet");
    assert_eq!(client.pending(), std::slice::from_ref(&commit));
    client.ok("diagnosticsSnapshot", json!({}));
    client.ok("statusSnapshot", json!({}));
    assert_eq!(client.rows(), 1);
    // The pump's drain, run by the owner between units of work, applies it.
    client.ok("drainRealtime", json!({}));
    assert_eq!(client.rows(), 2);

    // Preparing a round applies nothing; ending it without a reply does.
    server.push(delta(2, "t3"));
    client.await_event("realtime-wake");
    let token = json!({"round": client.prepare()["round"]});
    assert_eq!(client.rows(), 2);
    assert_eq!(
        client.ok("cancelSyncRound", token),
        json!({"cancelled": true})
    );
    assert_eq!(client.rows(), 3);
}

/// A host that never prepares a step keeps the pinned behaviour: every
/// command applies the traffic buffered before it returned.
#[test]
fn a_blocking_host_still_drains_after_every_command() {
    let server = Server::start();
    let client = Client::open(&server, 5000, 8000);
    server.upgrade(Answer::Ok);
    client.ok("connectRealtime", json!({}));
    assert_eq!(server.next().0, "handshake");
    for reply in [sections(true, vec![]), bootstrap()] {
        server.answer(Answer::Reply(reply));
        assert_eq!(client.ok("sync", json!({}))["ok"], true);
        assert_eq!(server.next().0, "ws");
    }
    client.events();

    server.push(delta(1, "t1"));
    client.await_event("realtime-wake");
    assert_eq!(client.rows(), 0, "the read precedes its own drain");
    assert_eq!(client.rows(), 1, "which applied the delta");
}
