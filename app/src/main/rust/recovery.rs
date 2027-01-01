// SPDX-License-Identifier: GPL-3.0-or-later
// Included by the live session only. All offsets here are compressed 40 ms frames.
use super::*;

const NEAR: u32 = 12;
const MISSED: usize = 40;
const GUARD: usize = 20;

fn gap(tokens: &[Token], frames: usize) -> bool {
    let mut last = 0;
    for t in tokens {
        if t.frame > last + NEAR * 2 { return true; }
        last = t.frame;
    }
    frames > (last + NEAR * 2) as usize
}

fn prefer_greedy(beam: &[Token], greedy: &[Token]) -> bool {
    let mut i = 0;
    let mut extra = 0;
    for t in greedy.iter().filter(|t| t.id != crate::text::EOU_TOKEN) {
        while i < beam.len() && beam[i].frame + NEAR < t.frame { i += 1; }
        if i == beam.len() || beam[i].frame > t.frame + NEAR {
            extra += 1;
            if extra == 3 { return true; }
        }
    }
    false
}

// Keep a guard before the next token because the recognizer emits words late.
fn holes(tokens: &[Token], speech: &[bool]) -> Vec<(usize, usize, usize)> {
    let mut out = Vec::new();
    let mut start = 0;
    for i in 0..=tokens.len() {
        let end = tokens.get(i).map_or(speech.len(), |t| (t.frame as usize).saturating_sub(GUARD).min(speech.len()));
        if start < end && speech[start..end].iter().filter(|&&v| v).count() >= MISSED {
            out.push((i, start, end));
        }
        if let Some(t) = tokens.get(i) { start = t.frame as usize + 1; }
    }
    out
}

pub(super) fn decode(s: &Session<'_>, x: &[f32], map: &[i64], beam: usize, final_pass: bool) -> Vec<Token> {
    let model = &s.m.asr;
    let Some((enc, n)) = model.encode_audio(x, s.lang) else { return Vec::new(); };
    let ctx = s.ctx_graph.as_ref();
    let mut tokens = model.search(&enc, n, s.lang, beam, true, ctx);
    if !gap(&tokens, map.len()) { return tokens; }
    if beam > 1 {
        // Share the expensive encoder output between the two searches.
        let greedy = model.search(&enc, n, s.lang, 1, true, None);
        if prefer_greedy(&tokens, &greedy) { tokens = greedy; }
    }
    if !final_pass { return tokens; }
    let speech: Vec<bool> = map.iter().map(|&f| f * FR >= s.open0 &&
        s.vf.get((f - s.aud0 / FR) as usize).copied().unwrap_or(false)).collect();
    // Backwards keeps splice positions valid. Limit work on long stretches of noise.
    for (i, start, end) in holes(&tokens, &speech).into_iter().rev().take(3) {
        for pad in [5, 10] {
            let mut audio = vec![0.0; pad * FR as usize];
            audio.extend_from_slice(&x[start * FR as usize..end * FR as usize]);
            audio.resize(audio.len() + TAIL, 0.0);
            let mut recovered = model.full(&audio, s.lang, beam, true, ctx);
            recovered.retain(|t| t.id != crate::text::EOU_TOKEN);
            if recovered.is_empty() { continue; }
            for t in &mut recovered {
                t.frame = (start + (t.frame as usize).saturating_sub(pad)).min(end - 1) as u32;
            }
            tokens.splice(i..i, recovered);
            break;
        }
    }
    tokens
}

// Leave a second of right context on a forced cut. Session::freeze retains
// left context for the next pass and filters its words by their start times.
pub(super) fn boundary(ws: &[W]) -> Option<usize> {
    let first = ws.first()?.t;
    let end = ws.last()?.te;
    let middle = (first + end) / 2.0;
    let candidates = (0..ws.len().saturating_sub(1)).filter(|&i| ws[i].te >= middle && ws[i].te <= end - 1.0);
    candidates.clone().filter(|&i| ws[i+1].t - ws[i].te >= 0.2)
        .max_by(|&i, &j| (ws[i+1].t - ws[i].te).total_cmp(&(ws[j+1].t - ws[j].te)))
        .or_else(|| candidates.last()).or_else(|| longest_pause(ws)).or_else(|| ws.len().checked_sub(2))
}

#[cfg(test)]
mod tests {
    use super::*;
    fn token(frame: u32) -> Token { Token { frame, id: 1, logp: 0.0 } }
    #[test]
    fn recover_only_uncovered_speech() {
        let b = [token(0), token(70)];
        assert!(gap(&b, 74));
        assert!(!prefer_greedy(&b, &[token(10), token(22), token(30)]));
        assert!(prefer_greedy(&b, &[token(18), token(22), token(30)]));
        assert_eq!(holes(&b, &[true; 80]), vec![(1, 1, 50)]);
        assert!(holes(&b, &[false; 80]).is_empty());
        assert!(holes(&[], &[true; 39]).is_empty());
        assert_eq!(holes(&[], &[true; 40]), vec![(0, 0, 40)]);
    }
    #[test]
    fn uninterrupted_speech_overlaps() {
        let words: Vec<W> = (0..12).map(|i| W { t: i as f64, te: i as f64 + 1.0, ..W::default() }).collect();
        assert_eq!(boundary(&words), Some(10));
        assert_eq!(boundary(&[]), None);
    }
}
