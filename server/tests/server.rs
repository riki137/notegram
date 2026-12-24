//! Black-box tests against the real binary. Every test starts its own server on its own data folder.
use serde_json::{json, Value};
use std::{
    collections::BTreeMap,
    io::{BufRead, BufReader, Read, Write},
    net::{TcpListener, TcpStream},
    path::PathBuf,
    process::{Child, Command, Stdio},
    sync::{
        atomic::{AtomicU64, Ordering},
        Arc, Mutex,
    },
    thread::{sleep, spawn},
    time::{Duration, Instant},
};

static NEXT: AtomicU64 = AtomicU64::new(1);

/// Devices send something derived from the password. To the server it is just 64 hex digits, and notes are any text.
fn auth(password: &str) -> String {
    format!("{:0<64}", password.bytes().map(|b| format!("{b:02x}")).collect::<String>())
}

fn uuid() -> String {
    format!("00000000-0000-7000-8000-{:012x}", NEXT.fetch_add(1, Ordering::Relaxed))
}

struct Server {
    child: Child,
    dir: PathBuf,
    port: u16,
}

impl Server {
    fn start() -> Self {
        let port = TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
        let dir = std::env::temp_dir().join(format!("notegram-test-{}-{port}", std::process::id()));
        let child = Self::spawn(&dir, port);
        Self { child, dir, port }
    }
    fn spawn(dir: &PathBuf, port: u16) -> Child {
        let child = Command::new(env!("CARGO_BIN_EXE_notegram"))
            .env("NOTEGRAM_DATA", dir)
            .env("NOTEGRAM_PORT", port.to_string())
            .stdout(Stdio::null())
            .spawn()
            .unwrap();
        let t = Instant::now();
        while TcpStream::connect(("127.0.0.1", port)).is_err() {
            assert!(t.elapsed() < Duration::from_secs(10), "server did not start");
            sleep(Duration::from_millis(10));
        }
        child
    }
    fn crash_and_restart(&mut self) {
        self.child.kill().unwrap(); // SIGKILL
        self.child.wait().unwrap();
        self.child = Self::spawn(&self.dir, self.port);
    }
    fn client(&self, path: &str, name: &str) -> Client {
        let base = format!("http://127.0.0.1:{}", self.port);
        let r: Value = ureq::post(&format!("{base}{path}"))
            .send_json(json!({ "name": name, "auth": auth("password1"), "device": "test", "native": true }))
            .unwrap()
            .into_json()
            .unwrap();
        Client { base, token: r["token"].as_str().unwrap().into(), media: r["media_key"].as_str().unwrap().into() }
    }
}

impl Drop for Server {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

#[derive(Clone)]
struct Client {
    base: String,
    token: String,
    media: String,
}

impl Client {
    fn req(&self, method: &str, path: &str) -> ureq::Request {
        ureq::request(method, &format!("{}{path}", self.base)).set("Authorization", &format!("Bearer {}", self.token))
    }
    /// Status and JSON body.
    fn call(&self, method: &str, path: &str, body: Value) -> (u16, Value) {
        let req = self.req(method, path);
        match if body.is_null() { req.call() } else { req.send_json(body) } {
            Ok(r) | Err(ureq::Error::Status(_, r)) => (r.status(), r.into_json().unwrap_or(Value::Null)),
            Err(_) => (0, Value::Null),
        }
    }
    fn send(&self, body: &str) -> String {
        let id = uuid();
        assert_eq!(self.call("PUT", &format!("/api/messages/{id}"), json!({ "data": body })).0, 200);
        id
    }
    fn list(&self, query: &str) -> Vec<Value> {
        let (status, v) = self.call("GET", &format!("/api/messages{query}"), Value::Null);
        assert_eq!(status, 200);
        v["messages"].as_array().unwrap().clone()
    }
    fn events(&self, since: i64) -> Option<impl Iterator<Item = Value>> {
        let r = self.req("GET", &format!("/api/events?since={since}")).call().ok()?;
        let lines = BufReader::new(r.into_reader()).lines().map_while(Result::ok);
        Some(lines.filter_map(|l| l.strip_prefix("data: ").map(|d| serde_json::from_str(d).unwrap())))
    }
    fn upload(&self, data: &[u8]) -> String {
        let id = uuid();
        let meta = json!({ "id": id, "size": data.len() });
        assert_eq!(self.call("POST", "/api/files", meta).0, 200);
        self.req("PATCH", &format!("/api/files/{id}?offset=0")).send_bytes(data).unwrap();
        id
    }
}

#[test]
fn sync_survives_crashes_disconnects_and_retries() {
    let server = Arc::new(Mutex::new(Server::start()));
    let me = server.lock().unwrap().client("/api/setup", "me");
    let stop = Arc::new(Mutex::new(None::<i64>)); // the final change number, once known

    // Two devices follow the stream and hang up after a few events, over and over.
    let readers: Vec<_> = (0..2)
        .map(|n| {
            let (me, stop) = (me.clone(), stop.clone());
            spawn(move || {
                let (mut cursor, mut state, mut round) = (0, BTreeMap::new(), 0);
                loop {
                    round += 1;
                    if let Some(events) = me.events(cursor) {
                        for (i, e) in events.enumerate() {
                            assert_eq!(e["reset"], false);
                            for m in e["messages"].as_array().unwrap() {
                                assert!(m["seq"].as_i64().unwrap() > cursor, "went backwards");
                                state.insert(m["id"].as_str().unwrap().to_string(), m.clone());
                            }
                            cursor = e["cursor"].as_i64().unwrap();
                            if stop.lock().unwrap().is_some_and(|last| cursor >= last) {
                                return state;
                            }
                            if i >= (round + n) % 7 {
                                break;
                            }
                        }
                    }
                    sleep(Duration::from_millis(5));
                }
            })
        })
        .collect();

    // Two devices write. Every request is retried until it is acknowledged, and some are sent twice.
    let writers: Vec<_> = (0..2)
        .map(|w| {
            let me = me.clone();
            spawn(move || {
                let retry = |method: &str, path: &str, body: Value| {
                    while !matches!(me.call(method, path, body.clone()).0, 200 | 204) {
                        sleep(Duration::from_millis(10));
                    }
                };
                for i in 0..150 {
                    let path = format!("/api/messages/{}", uuid());
                    let body = json!({ "data": format!("w{w} m{i}") });
                    retry("PUT", &path, body.clone());
                    match i % 5 {
                        0 => retry("PUT", &path, body),
                        1 => retry("PATCH", &path, json!({ "data": format!("w{w} m{i} edited") })),
                        2 => retry("DELETE", &path, Value::Null),
                        _ => {}
                    }
                }
            })
        })
        .collect();
    for _ in 0..4 {
        sleep(Duration::from_millis(120));
        server.lock().unwrap().crash_and_restart();
    }
    writers.into_iter().for_each(|w| w.join().unwrap());
    let last = me.call("GET", "/api/messages", Value::Null).1["cursor"].as_i64().unwrap();
    *stop.lock().unwrap() = Some(last);
    let last_id = me.send("the end"); // wakes the readers
    let states: Vec<_> = readers.into_iter().map(|r| r.join().unwrap()).collect();

    for mut state in states {
        state.remove(&last_id);
        assert_eq!(state.len(), 300, "lost or duplicated messages");
        let live = state.values().filter(|m| m["deleted"] == false).count();
        assert_eq!(live, 240);
        assert_eq!(state.values().filter(|m| m["data"].as_str().is_some_and(|d| d.ends_with("edited"))).count(), 60);
        let times: std::collections::BTreeSet<_> = state.values().map(|m| m["created_at"].as_i64()).collect();
        assert_eq!(times.len(), 300, "the order must be unambiguous");
    }
}

#[test]
fn another_device_gets_a_message_quickly() {
    let server = Server::start();
    let me = server.client("/api/setup", "me");
    let mut events = me.events(0).unwrap();
    assert_eq!(events.next().unwrap()["messages"], json!([]));
    let mut times = vec![];
    for i in 0..20 {
        let t = Instant::now();
        me.send(&i.to_string());
        assert_eq!(events.next().unwrap()["messages"][0]["data"], i.to_string());
        times.push(t.elapsed());
    }
    times.sort();
    let (typical, worst) = (times[10], times[19]);
    println!("typical delivery: {typical:?}, slowest: {worst:?}");
    // One slow disk flush on a busy machine is fine, being slow every time is not.
    assert!(typical < Duration::from_millis(75) && worst < Duration::from_secs(1), "{times:?}");
}

#[test]
fn messages_edit_delete_and_page() {
    let server = Server::start();
    let me = server.client("/api/setup", "me");
    let a = me.send("a");
    let file = me.upload(b"%PDF");
    let b = uuid();
    let (status, m) = me.call("PUT", &format!("/api/messages/{b}"), json!({ "data": "b", "files": [file] }));
    assert_eq!((status, &m["data"], &m["deleted"]), (200, &json!("b"), &json!(false)));
    assert_eq!(me.call("PATCH", &format!("/api/messages/{a}"), json!({ "data": "changed" })).1["data"], "changed");
    assert_eq!(me.call("PUT", &format!("/api/messages/{}", uuid()), json!({ "data": "" })).0, 400);

    // A link preview changes only the version it was made for, and isn't an edit.
    let c = uuid();
    let (path, seq) = (format!("/api/messages/{c}"), |m: &Value| m["seq"].as_i64().unwrap());
    let first = me.call("PUT", &path, json!({ "data": "c" })).1;
    let second = me.call("PATCH", &path, json!({ "data": "with preview", "seq": seq(&first) })).1;
    assert_eq!((&second["data"], &second["edited_at"]), (&json!("with preview"), &Value::Null));
    assert!(seq(&second) > seq(&first));
    assert_eq!(me.call("PATCH", &path, json!({ "data": "late", "seq": seq(&first) })).1, second);
    assert_eq!(me.call("DELETE", &path, Value::Null).0, 204);
    assert_eq!(me.call("PATCH", &path, json!({ "data": "late", "seq": seq(&second) })).1["data"], Value::Null);

    // Deleting removes the bytes, and wins over a late edit or create.
    assert!(server.dir.join("files").join(&file).exists());
    assert_eq!(me.call("DELETE", &format!("/api/messages/{b}"), Value::Null).0, 204);
    assert!(!server.dir.join("files").join(&file).exists());
    assert_eq!(me.call("PATCH", &format!("/api/messages/{b}"), json!({ "data": "x" })).1["data"], Value::Null);
    let never_arrived = uuid();
    assert_eq!(me.call("DELETE", &format!("/api/messages/{never_arrived}"), Value::Null).0, 204);
    assert_eq!(me.call("PUT", &format!("/api/messages/{never_arrived}"), json!({ "data": "x" })).1["deleted"], true);

    for i in 0..120 {
        me.send(&format!("m{i}"));
    }
    let first = me.list("");
    let second = me.list(&format!("?before={}", first[99]["created_at"]));
    assert_eq!((first.len(), &first[0]["data"], second.len()), (100, &json!("m119"), 21));

    // A client that is ahead of the server (restored backup) is told to start over.
    assert_eq!(me.events(9999).unwrap().next().unwrap()["reset"], true);
}

#[test]
fn accounts_are_isolated() {
    let server = Server::start();
    let me = server.client("/api/setup", "me");
    assert_eq!(me.call("POST", "/api/users", json!({ "name": "eve", "auth": auth("password1") })).0, 201);
    let eve = server.client("/api/login", "eve");
    let file = me.upload(b"secret");
    let id = uuid();
    me.call("PUT", &format!("/api/messages/{id}"), json!({ "data": "secret", "files": [file] }));
    let path = format!("/api/messages/{id}");

    assert_eq!(eve.list("").len(), 0);
    assert_eq!(eve.events(0).unwrap().next().unwrap()["messages"], json!([]));
    assert_eq!(eve.call("PATCH", &path, json!({ "data": "x" })).0, 404);
    assert_eq!(eve.call("DELETE", &path, Value::Null).0, 404);
    assert_eq!(eve.call("PUT", &path, json!({ "data": "x" })).0, 409);
    assert_eq!(eve.call("PUT", &format!("/api/messages/{}", uuid()), json!({ "data": "x", "files": [file] })).0, 409);
    assert_eq!(eve.call("GET", &format!("/files/{file}"), Value::Null).0, 404);
    assert_eq!(eve.call("PATCH", &format!("/api/files/{file}?offset=0"), json!("x")).0, 404);
    assert_eq!(eve.call("GET", "/api/users", Value::Null).0, 403);

    let get = |k: &str| ureq::get(&format!("{}/files/{file}?k={k}", me.base)).call();
    let mine = get(&me.media).unwrap();
    assert!(mine.header("content-type") == Some("application/octet-stream"));
    assert_eq!(mine.into_string().unwrap(), "secret");
    assert!(get(&eve.media).is_err() && get("x").is_err());
    // The media key opens nothing but media.
    assert!(ureq::get(&format!("{}/api/messages?k={}", me.base, me.media)).call().is_err());

    // Signing a device out ends its open event stream.
    let mut stream = eve.events(0).unwrap();
    stream.next();
    assert_eq!(eve.call("POST", "/api/logout", Value::Null).0, 204);
    assert!(stream.next().is_none());
    assert_eq!(eve.call("GET", "/api/me", Value::Null).0, 401);
}

#[test]
fn signing_in() {
    let server = Server::start();
    let me = server.client("/api/setup", "me");
    let post = |path: &str, body: Value| me.call("POST", path, body);
    assert_eq!(post("/api/setup", json!({ "name": "x", "auth": auth("password1") })).0, 409);

    // The first device creates the account's key. Nobody can replace it without knowing it.
    let login = |password: &str| post("/api/login", json!({ "name": "me", "auth": auth(password), "native": true }));
    assert_eq!(login("password1").1["key"], Value::Null);
    assert_eq!(me.call("PUT", "/api/key", json!({ "key": "k1" })).0, 204);
    assert_eq!(me.call("PUT", "/api/key", json!({ "key": "other" })).0, 409);
    assert_eq!(login("password1").1["key"], "k1");
    assert_eq!(me.call("PUT", "/api/key", json!({ "key": "k2", "replaces": "k1" })).0, 204);

    let code = post("/api/pair", json!({ "key": "for the other device" })).1["code"].clone();
    let claimed = post("/api/pair/claim", json!({ "code": code, "native": true })).1;
    assert!(claimed["token"].is_string() && claimed["key"] == "for the other device");
    assert_eq!(post("/api/pair/claim", json!({ "code": code, "native": true })).0, 410, "a code works once");

    let change = |old: &str| post("/api/password", json!({ "old": auth(old), "new": auth("password2"), "key": "k3" })).0;
    assert_eq!((change("wrong"), change("password1")), (400, 204));
    assert_eq!((login("password1").0, login("password2").1["key"].clone()), (401, json!("k3")));

    // Apps from before the encryption send the password itself. They are told to update.
    let old = post("/api/login", json!({ "name": "me", "password": "password2", "native": true }));
    assert!(old.0 == 400 && old.1["error"].as_str().unwrap().contains("newer app"));

    let web = ureq::post(&format!("{}/api/login", me.base))
        .set("X-Forwarded-Proto", "https")
        .send_json(json!({ "name": "ME", "auth": auth("password2") }))
        .unwrap();
    let cookie = web.header("set-cookie").unwrap().to_string();
    assert!(cookie.contains("HttpOnly; SameSite=Strict") && cookie.contains("; Secure"));
    assert!(web.into_json::<Value>().unwrap()["token"].is_null());
    let value = cookie.split(';').next().unwrap();
    assert_eq!(ureq::get(&format!("{}/api/me", me.base)).set("Cookie", value).call().unwrap().status(), 200);

    let bad = || post("/api/login", json!({ "name": "me", "auth": auth("wrong") })).0;
    assert_eq!((0..6).map(|_| bad()).collect::<Vec<_>>(), [401, 401, 401, 401, 401, 429]);
}

#[test]
fn an_interrupted_upload_resumes() {
    let server = Server::start();
    let me = server.client("/api/setup", "me");
    let data: Vec<u8> = (0..5_000_000u32).map(|i| (i.wrapping_mul(2654435761) >> 24) as u8).collect();
    let id = uuid();
    let meta = json!({ "id": id, "size": data.len() });
    assert_eq!(me.call("POST", "/api/files", meta.clone()).1["received"], 0);

    // Promise 5 MB, send 2 MB, then drop the connection.
    let mut tcp = TcpStream::connect(("127.0.0.1", server.port)).unwrap();
    write!(
        tcp,
        "PATCH /api/files/{id}?offset=0 HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {}\r\nContent-Length: {}\r\n\r\n",
        me.token,
        data.len()
    )
    .unwrap();
    tcp.write_all(&data[..2_000_000]).unwrap();
    drop(tcp);
    sleep(Duration::from_millis(200));

    let message = format!("/api/messages/{}", uuid());
    assert_eq!(me.call("PUT", &message, json!({ "data": "x", "files": [id] })).0, 409, "incomplete files can't be attached");
    let received = me.call("POST", "/api/files", meta).1["received"].as_u64().unwrap() as usize;
    assert!(received > 0 && received <= 2_000_000);
    // Overlap on purpose: a resume may repeat bytes that already arrived.
    let from = received - 1000;
    me.req("PATCH", &format!("/api/files/{id}?offset={from}")).send_bytes(&data[from..]).unwrap();
    assert_eq!(me.call("PUT", &message, json!({ "data": "x", "files": [id] })).0, 200);

    let mut got = Vec::new();
    me.req("GET", &format!("/files/{id}")).call().unwrap().into_reader().read_to_end(&mut got).unwrap();
    assert!(got == data, "the file changed on the way");
    let part = me.req("GET", &format!("/files/{id}")).set("Range", "bytes=100-199").call().unwrap();
    assert_eq!(part.status(), 206);
    let mut got = Vec::new();
    part.into_reader().read_to_end(&mut got).unwrap();
    assert_eq!(got, data[100..200]);
}
