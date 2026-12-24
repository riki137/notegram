//! Title and description of a page, for notes that are nothing but a link.
use crate::Result;
use std::{
    io::{Error, ErrorKind, Read},
    net::{IpAddr, SocketAddr, ToSocketAddrs},
    time::Duration,
};

/// YouTube has the description more than 800 kB into the page.
const LIMIT: usize = 1024 * 1024;

#[derive(serde::Serialize)]
pub struct Preview {
    title: String,
    description: String,
}

/// None when the page has no title. An error means that it can't be reached now.
pub fn fetch(url: &str, resolver: impl ureq::Resolver + 'static) -> Result<Option<Preview>> {
    let page = ureq::AgentBuilder::new()
        .resolver(resolver)
        .timeout_connect(Duration::from_secs(5))
        .timeout(Duration::from_secs(10))
        .user_agent("Mozilla/5.0 (compatible; Notegram link preview)")
        .build()
        .get(url)
        .set("Accept", "text/html")
        .call();
    let page = match page {
        Ok(page) => page,
        Err(ureq::Error::Status(400..=428 | 430..=499, _)) => return Ok(None),
        Err(e) => return Err(e.to_string()),
    };
    if !["text/html", "application/xhtml+xml"].contains(&page.content_type()) {
        return Ok(None);
    }
    let mut reader = page.into_reader();
    let mut html = Vec::new();
    let mut chunk = [0; 16 * 1024];
    while html.len() < LIMIT {
        let n = reader.read(&mut chunk).map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        let new = html.len().saturating_sub(4);
        html.extend_from_slice(&chunk[..n]);
        if html[new..].windows(5).any(|w| w.eq_ignore_ascii_case(b"<body")) {
            break;
        }
    }
    Ok(parse(&String::from_utf8_lossy(&html)).map(|(title, description)| Preview { title, description }))
}

/// Every connection, redirects included, goes through here. A page must not make this computer open something
/// in the home network by itself.
pub fn public_only(address: &str) -> std::io::Result<Vec<SocketAddr>> {
    let found: Vec<_> = address.to_socket_addrs()?.filter(|a| is_public(a.ip())).collect();
    if found.is_empty() { Err(Error::new(ErrorKind::PermissionDenied, "private address")) } else { Ok(found) }
}

fn is_public(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(ip) => {
            let [a, b, c, _] = ip.octets();
            !(ip.is_private()
                || ip.is_loopback()
                || ip.is_link_local()
                || a == 0
                || a >= 224
                || (a == 100 && b & 0xc0 == 64) // carrier NAT, Tailscale
                || (a == 192 && b == 0 && c == 0)
                || (a == 198 && b & 0xfe == 18))
        }
        // Only global unicast, without the ranges that wrap an IPv4 address (Teredo, 6to4).
        IpAddr::V6(ip) => {
            let [a, b, ..] = ip.segments();
            a & 0xe000 == 0x2000 && a != 0x2002 && (a, b) != (0x2001, 0)
        }
    }
}

/// Reads only what is needed from the head of a page. The description may be empty, the title not.
// ponytail: UTF-8 only. Add encoding_rs if pages in older encodings turn out to matter.
fn parse(html: &str) -> Option<(String, String)> {
    let [mut title, mut og_title, mut description, mut og_description] = [const { String::new() }; 4];
    let mut rest = html;
    while let Some((_, tag)) = rest.split_once('<') {
        rest = tag;
        if let Some(comment) = tag.strip_prefix("!--") {
            rest = comment.split_once("-->").map_or("", |(_, after)| after);
            continue;
        }
        let name = tag.split(|c: char| !c.is_ascii_alphanumeric()).next().unwrap_or("").to_ascii_lowercase();
        match name.as_str() {
            "body" => break,
            // Their content isn't markup: a script may well contain "<meta".
            "title" | "script" | "style" => {
                let Some((_, inside)) = tag.split_once('>') else { break };
                let ends = |i: &usize| inside[i + 2..].get(..name.len()).is_some_and(|t| t.eq_ignore_ascii_case(&name));
                let Some(end) = inside.match_indices("</").map(|(i, _)| i).find(ends) else { break };
                if name == "title" && title.is_empty() {
                    title = clean(&inside[..end], 200);
                }
                rest = &inside[end..];
            }
            "meta" => {
                rest = &tag["meta".len()..];
                let (mut key, mut content) = (String::new(), "");
                while let Some((name, value, after)) = attribute(rest) {
                    rest = after;
                    if name.eq_ignore_ascii_case("content") {
                        content = value;
                    } else if name.eq_ignore_ascii_case("property") || name.eq_ignore_ascii_case("name") {
                        key = value.to_ascii_lowercase();
                    }
                }
                match key.as_str() {
                    "og:title" if og_title.is_empty() => og_title = clean(content, 200),
                    "og:description" if og_description.is_empty() => og_description = clean(content, 400),
                    "description" if description.is_empty() => description = clean(content, 400),
                    _ => {}
                }
            }
            _ => {}
        }
    }
    let title = if og_title.is_empty() { title } else { og_title };
    let mut description = if og_description.is_empty() { description } else { og_description };
    if description == title {
        description.clear();
    }
    let readable = !title.is_empty() && !title.contains('\u{fffd}') && !description.contains('\u{fffd}');
    readable.then_some((title, description))
}

/// Name, value and what follows. None at the end of the tag.
fn attribute(s: &str) -> Option<(&str, &str, &str)> {
    let s = s.trim_start_matches(|c: char| c.is_ascii_whitespace() || c == '/');
    if s.is_empty() || s.starts_with('>') {
        return None;
    }
    let (name, rest) = s.split_at(s.find(|c: char| c.is_ascii_whitespace() || "=>/".contains(c)).unwrap_or(s.len()));
    let Some(value) = rest.trim_start().strip_prefix('=') else { return Some((name, "", rest)) };
    let value = value.trim_start();
    for quote in ['"', '\''] {
        if let Some(value) = value.strip_prefix(quote) {
            return value.split_once(quote).map(|(value, rest)| (name, value, rest));
        }
    }
    let (value, rest) = value.split_at(value.find(|c: char| c.is_ascii_whitespace() || c == '>').unwrap_or(value.len()));
    Some((name, value, rest))
}

fn clean(s: &str, limit: usize) -> String {
    let s = html_escape::decode_html_entities(s).split_whitespace().collect::<Vec<_>>().join(" ");
    match s.char_indices().nth(limit) {
        Some((end, _)) => format!("{}…", s[..end].trim_end()),
        None => s,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pages_are_fetched() {
        use std::{io::Write, net::TcpListener};
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = |path| format!("http://{}{path}", listener.local_addr().unwrap());
        let (page, picture, missing, broken) = (url("/page"), url("/picture"), url("/missing"), url("/broken"));
        std::thread::spawn(move || {
            for mut tcp in listener.incoming().flatten() {
                let mut request = [0; 4096];
                let n = tcp.read(&mut request).unwrap();
                let answer = match String::from_utf8_lossy(&request[..n]).split(' ').nth(1).unwrap() {
                    "/page" => "200 OK\r\nContent-Type: text/html",
                    "/picture" => "200 OK\r\nContent-Type: image/png",
                    "/missing" => "404 Not Found\r\nContent-Type: text/html",
                    _ => "503 Busy\r\nContent-Type: text/html",
                };
                let _ = write!(tcp, "HTTP/1.1 {answer}\r\nConnection: close\r\n\r\n<title>Marmalade</title><meta name=description content='Seville oranges'>");
            }
        });
        let all = |address: &str| address.to_socket_addrs().map(|a| a.collect::<Vec<_>>());
        let found = fetch(&page, all).unwrap().unwrap();
        assert_eq!((&*found.title, &*found.description), ("Marmalade", "Seville oranges"));
        assert!(fetch(&picture, all).unwrap().is_none());
        assert!(fetch(&missing, all).unwrap().is_none());
        assert!(fetch(&broken, all).is_err());
        assert!(fetch(&page, public_only).is_err());
    }

    #[test]
    fn the_head_of_a_page_is_read() {
        let page = |html| parse(html).map(|(t, d)| format!("{t}|{d}"));
        assert_eq!(page("<html><TITLE lang=sk>Žltý\n  kôň &amp; &aacute;&#39;</Title>").as_deref(), Some("Žltý kôň & á'|"));
        assert_eq!(
            page(
                r#"<!-- <title>no</title> --><script>"<title>no</title><meta name=description content=no>"</script>
                <title>Plain</title><meta charset=utf-8><meta content='It&quot;s > "it"' property="og:title"/>
                <META NAME=description CONTENT=short><meta property=og:description content="Long one"><body><title>no</title>"#
            )
            .as_deref(),
            Some(r#"It"s > "it"|Long one"#)
        );
        assert_eq!(page("<title>Same</title><meta name=description content=Same>").as_deref(), Some("Same|"));
        for broken in ["", "<", "<meta", "<meta =", "<meta content=\"ž", "<title>ž", "<title", "<!--", "<title>\u{fffd}</title>", "<title> </title>"] {
            assert_eq!(page(broken), None, "{broken}");
        }
        assert_eq!(clean(&"ž".repeat(300), 200).chars().count(), 201);
    }

    #[test]
    fn private_addresses_are_refused() {
        for ip in ["127.0.0.1", "10.1.2.3", "192.168.1.1", "172.17.0.1", "169.254.169.254", "100.100.1.1", "0.0.0.0", "255.255.255.255", "::1", "::", "fd00::1", "fe80::1", "::ffff:127.0.0.1", "64:ff9b::7f00:1", "2002:7f00:1::"] {
            assert!(!is_public(ip.parse().unwrap()), "{ip}");
        }
        for ip in ["1.1.1.1", "100.128.0.1", "2606:4700:4700::1111"] {
            assert!(is_public(ip.parse().unwrap()), "{ip}");
        }
        for host in ["localhost:80", "127.0.0.1:80", "[::1]:80"] {
            assert!(public_only(host).is_err(), "{host}");
        }
    }
}
