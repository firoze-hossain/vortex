//! vortex-core/src/torrent/dht.rs
//! Real BEP-0005 BitTorrent Mainline DHT (KRPC over UDP) peer discovery for trackerless magnets & swarms.

use std::collections::{BTreeMap, HashSet};
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4, ToSocketAddrs, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use crate::bencode::Value;

pub const DHT_BOOTSTRAP_NODES: &[&str] = &[
    "router.bittorrent.com:6881",
    "dht.transmissionbt.com:6881",
    "router.utorrent.com:6881",
    "dht.aelitis.com:6881",
];

#[derive(Clone, Debug)]
pub struct DhtNode {
    pub id: [u8; 20],
    pub addr: SocketAddr,
}

#[derive(Clone, Debug, Default)]
pub struct DhtQueryResult {
    pub peers: Vec<SocketAddr>,
    pub nodes: Vec<DhtNode>,
}

/// Generates a pseudo-random 20-byte DHT node ID.
pub fn generate_node_id() -> [u8; 20] {
    let mut id = [0u8; 20];
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0x564F_5254_4558);
    let pid = std::process::id() as u128;
    let mut state = nanos ^ (pid << 32) ^ 0x9E37_79B9_7F4A_7C15_1234_5678_9ABC_DEF0;
    for chunk in id.chunks_mut(4) {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        let bytes = (state as u32).to_be_bytes();
        chunk.copy_from_slice(&bytes[..chunk.len()]);
    }
    id
}

/// Builds a BEP-0005 KRPC `get_peers` query packet.
pub fn build_get_peers_query(tx_id: &[u8], node_id: &[u8; 20], info_hash: &[u8; 20]) -> Vec<u8> {
    let mut args = BTreeMap::new();
    args.insert(b"id".to_vec(), Value::Bytes(node_id.to_vec()));
    args.insert(b"info_hash".to_vec(), Value::Bytes(info_hash.to_vec()));

    let mut root = BTreeMap::new();
    root.insert(b"a".to_vec(), Value::Dict(args));
    root.insert(b"q".to_vec(), Value::Bytes(b"get_peers".to_vec()));
    root.insert(b"t".to_vec(), Value::Bytes(tx_id.to_vec()));
    root.insert(b"y".to_vec(), Value::Bytes(b"q".to_vec()));
    Value::Dict(root).encode()
}

/// Parses a BEP-0005 KRPC response (`y == "r"`) extracting compact `values` (peers) and `nodes`.
pub fn parse_krpc_response(packet: &[u8]) -> Option<DhtQueryResult> {
    let val = Value::decode(packet).ok()?;
    if val.dict_get_str("y") != Some("r") {
        return None;
    }
    let r = val.dict_get("r")?;
    let mut out = DhtQueryResult::default();

    if let Some(values_val) = r.dict_get("values") {
        if let Some(list) = values_val.as_list() {
            for item in list {
                if let Some(b) = item.as_bytes() {
                    if b.len() == 6 {
                        let ip = Ipv4Addr::new(b[0], b[1], b[2], b[3]);
                        let port = u16::from_be_bytes([b[4], b[5]]);
                        if port > 0 && !ip.is_unspecified() {
                            out.peers.push(SocketAddr::V4(SocketAddrV4::new(ip, port)));
                        }
                    }
                }
            }
        }
    }

    if let Some(nodes_val) = r.dict_get("nodes") {
        if let Some(raw) = nodes_val.as_bytes() {
            out.nodes.extend(parse_compact_nodes(raw));
        }
    }

    Some(out)
}

/// Parses concatenated 26-byte compact node entries (`20-byte id + 4-byte IPv4 + 2-byte port`).
pub fn parse_compact_nodes(raw: &[u8]) -> Vec<DhtNode> {
    let mut nodes = Vec::new();
    for chunk in raw.chunks_exact(26) {
        let mut id = [0u8; 20];
        id.copy_from_slice(&chunk[0..20]);
        let ip = Ipv4Addr::new(chunk[20], chunk[21], chunk[22], chunk[23]);
        let port = u16::from_be_bytes([chunk[24], chunk[25]]);
        if port > 0 && !ip.is_unspecified() {
            nodes.push(DhtNode {
                id,
                addr: SocketAddr::V4(SocketAddrV4::new(ip, port)),
            });
        }
    }
    nodes
}

fn xor_distance(a: &[u8; 20], b: &[u8; 20]) -> [u8; 20] {
    let mut d = [0u8; 20];
    for i in 0..20 {
        d[i] = a[i] ^ b[i];
    }
    d
}

/// Performs iterative BEP-0005 DHT `get_peers` lookups starting from public bootstrap routers.
pub fn discover_peers(
    info_hash: [u8; 20],
    stop: &AtomicBool,
    max_rounds: usize,
) -> Vec<SocketAddr> {
    let Ok(sock) = UdpSocket::bind("0.0.0.0:0") else {
        return Vec::new();
    };
    let _ = sock.set_read_timeout(Some(Duration::from_millis(450)));
    let _ = sock.set_write_timeout(Some(Duration::from_millis(450)));

    let node_id = generate_node_id();
    let mut discovered_peers: HashSet<SocketAddr> = HashSet::new();
    let mut queried_addrs: HashSet<SocketAddr> = HashSet::new();
    let mut frontier: Vec<DhtNode> = Vec::new();

    for host in DHT_BOOTSTRAP_NODES {
        if let Ok(addrs) = host.to_socket_addrs() {
            for addr in addrs {
                if addr.is_ipv4() {
                    frontier.push(DhtNode {
                        id: [0u8; 20],
                        addr,
                    });
                    break;
                }
            }
        }
    }

    let mut tx_counter: u16 = 1;
    let mut buf = [0u8; 4096];

    for _round in 0..max_rounds.max(1) {
        if stop.load(Ordering::Relaxed) || frontier.is_empty() {
            break;
        }

        // Sort closest nodes to info_hash first
        frontier.sort_by(|a, b| xor_distance(&a.id, &info_hash).cmp(&xor_distance(&b.id, &info_hash)));

        let mut sent = 0usize;
        let mut next_frontier = Vec::new();
        for node in frontier.drain(..) {
            if queried_addrs.contains(&node.addr) {
                continue;
            }
            if sent >= 12 {
                next_frontier.push(node);
                continue;
            }
            queried_addrs.insert(node.addr);
            let tx = tx_counter.to_be_bytes();
            tx_counter = tx_counter.wrapping_add(1);
            let pkt = build_get_peers_query(&tx, &node_id, &info_hash);
            let _ = sock.send_to(&pkt, node.addr);
            sent += 1;
        }
        frontier = next_frontier;

        if sent == 0 {
            break;
        }

        // Collect responses for up to ~1.2s per round
        let deadline = std::time::Instant::now() + Duration::from_millis(1200);
        while std::time::Instant::now() < deadline && !stop.load(Ordering::Relaxed) {
            match sock.recv_from(&mut buf) {
                Ok((n, _from)) => {
                    if let Some(res) = parse_krpc_response(&buf[..n]) {
                        for p in res.peers {
                            discovered_peers.insert(p);
                        }
                        for node in res.nodes {
                            if !queried_addrs.contains(&node.addr) {
                                frontier.push(node);
                            }
                        }
                    }
                }
                Err(_) => break,
            }
        }

        if discovered_peers.len() >= 50 {
            break;
        }
    }

    discovered_peers.into_iter().collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_krpc_query_and_response_parsing() {
        let node_id = [0x11u8; 20];
        let info_hash = [0x22u8; 20];
        let q = build_get_peers_query(b"aa", &node_id, &info_hash);
        let decoded = Value::decode(&q).unwrap();
        assert_eq!(decoded.dict_get_str("q"), Some("get_peers"));
        assert_eq!(decoded.dict_get_str("y"), Some("q"));

        // Build synthetic KRPC response with 1 peer and 1 compact node
        let mut peer_bytes = Vec::new();
        peer_bytes.extend_from_slice(&[192, 168, 1, 10]);
        peer_bytes.extend_from_slice(&6881u16.to_be_bytes());

        let mut node_bytes = Vec::new();
        node_bytes.extend_from_slice(&[0x33u8; 20]);
        node_bytes.extend_from_slice(&[10, 0, 0, 5]);
        node_bytes.extend_from_slice(&51413u16.to_be_bytes());

        let mut r = BTreeMap::new();
        r.insert(b"id".to_vec(), Value::Bytes(vec![0x44u8; 20]));
        r.insert(b"values".to_vec(), Value::List(vec![Value::Bytes(peer_bytes)]));
        r.insert(b"nodes".to_vec(), Value::Bytes(node_bytes));

        let mut resp = BTreeMap::new();
        resp.insert(b"t".to_vec(), Value::Bytes(b"aa".to_vec()));
        resp.insert(b"y".to_vec(), Value::Bytes(b"r".to_vec()));
        resp.insert(b"r".to_vec(), Value::Dict(r));

        let parsed = parse_krpc_response(&Value::Dict(resp).encode()).unwrap();
        assert_eq!(parsed.peers.len(), 1);
        assert_eq!(parsed.peers[0], "192.168.1.10:6881".parse().unwrap());
        assert_eq!(parsed.nodes.len(), 1);
        assert_eq!(parsed.nodes[0].addr, "10.0.0.5:51413".parse().unwrap());
    }
}
