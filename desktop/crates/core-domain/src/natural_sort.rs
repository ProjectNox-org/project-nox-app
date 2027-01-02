use std::cmp::Ordering;

/// Case-insensitive Unicode natural sort comparator with decimal & multi-dot awareness.
/// Matches Android's `compareToCaseInsensitiveNaturalOrder` semantics so `"Ch 2" < "Ch 10"`
/// and `"1.5" < "1.10" < "2.0"`.
pub fn natural_cmp(a: &str, b: &str) -> Ordering {
    let mut ia = a.chars().peekable();
    let mut ib = b.chars().peekable();
    let mut prev_was_digit = false;
    let mut prev_was_dot_after_digit = false;

    while let (Some(&ca), Some(&cb)) = (ia.peek(), ib.peek()) {
        if ca.is_ascii_digit() && cb.is_ascii_digit() {
            let mut na = String::new();
            while let Some(&d) = ia.peek() {
                if d.is_ascii_digit() {
                    na.push(d);
                    ia.next();
                } else {
                    break;
                }
            }
            let mut nb = String::new();
            while let Some(&d) = ib.peek() {
                if d.is_ascii_digit() {
                    nb.push(d);
                    ib.next();
                } else {
                    break;
                }
            }
            let ta = na.trim_start_matches('0');
            let tb = nb.trim_start_matches('0');
            let ord = ta.len().cmp(&tb.len()).then_with(|| ta.cmp(tb));
            if ord != Ordering::Equal {
                return ord;
            }
            // Tie-break identical numeric values with fewer leading zeros first (`"2"` before `"02"`).
            let len_ord = na.len().cmp(&nb.len());
            if len_ord != Ordering::Equal {
                return len_ord;
            }
            prev_was_digit = true;
            prev_was_dot_after_digit = false;
        } else if prev_was_dot_after_digit && (ca.is_ascii_digit() != cb.is_ascii_digit()) {
            // Decimal chapter continuation (`"Cap 1.5.cbz"`) must sort AFTER integer chapter with extension (`"Cap 1.cbz"`).
            return if ca.is_ascii_digit() {
                Ordering::Greater
            } else {
                Ordering::Less
            };
        } else {
            let la = ca.to_lowercase();
            let lb = cb.to_lowercase();
            let ord = la.cmp(lb);
            if ord != Ordering::Equal {
                return ord;
            }
            prev_was_dot_after_digit = prev_was_digit && ca == '.';
            prev_was_digit = false;
            ia.next();
            ib.next();
        }
    }
    match (ia.peek(), ib.peek()) {
        (None, None) => a.cmp(b),
        (None, Some(_)) => Ordering::Less,
        (Some(_), None) => Ordering::Greater,
        _ => Ordering::Equal,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sorts_pages_chapters_decimals_and_unicode_naturally() {
        let mut pages = vec!["10.jpg", "2.jpg", "1.jpg", "02.jpg", "20.jpg"];
        pages.sort_by(|a, b| natural_cmp(a, b));
        assert_eq!(pages, vec!["1.jpg", "2.jpg", "02.jpg", "10.jpg", "20.jpg"]);

        let mut chs = vec!["Ch 10", "Ch 2.10", "Ch 2.2", "Ch 2", "Ch 1.5", "ch 1.12", "Ch 1"];
        chs.sort_by(|a, b| natural_cmp(a, b));
        assert_eq!(
            chs,
            vec!["Ch 1", "Ch 1.5", "ch 1.12", "Ch 2", "Ch 2.2", "Ch 2.10", "Ch 10"]
        );

        let mut files = vec!["Cap 10.cbz", "Cap 1.5.cbz", "Cap 2.cbz", "Cap 1.cbz"];
        files.sort_by(|a, b| natural_cmp(a, b));
        assert_eq!(
            files,
            vec!["Cap 1.cbz", "Cap 1.5.cbz", "Cap 2.cbz", "Cap 10.cbz"]
        );

        let mut uni = vec!["Capítulo 10", "Capítulo 2", "日本語 10", "日本語 2", "العربية 1"];
        uni.sort_by(|a, b| natural_cmp(a, b));
        assert_eq!(uni[0], "Capítulo 2");
        assert_eq!(uni[1], "Capítulo 10");
        assert_eq!(uni[3], "日本語 2");
        assert_eq!(uni[4], "日本語 10");
    }
}
