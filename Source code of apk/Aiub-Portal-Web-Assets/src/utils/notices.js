const NOTICE_STORAGE_KEY = 'aiub_plus_notice_state_v1';
const MAX_STORED_IDS = 350;

export function canonicalNoticeId(url, title = '', date = '') {
    try {
        if (url) {
            const parsed = new URL(url, 'https://www.aiub.edu');
            const host = parsed.hostname.toLowerCase().replace(/^www\./, '');
            const path = parsed.pathname.replace(/\/+$/, '').toLowerCase();
            return `https://${host}${path}`;
        }
    } catch (_) {}
    return `${String(title).trim().toLowerCase()}|${String(date).trim().toLowerCase()}`;
}

function normalizeList(arr) {
    if (!Array.isArray(arr)) return [];
    const seen = new Set();
    const out = [];
    for (const item of arr) {
        if (typeof item !== 'string' || !item) continue;
        const norm = item.startsWith('http') ? canonicalNoticeId(item) : item;
        if (!seen.has(norm)) {
            seen.add(norm);
            out.push(norm);
        }
    }
    return out.slice(-MAX_STORED_IDS);
}

export function loadNoticeState() {
    let bridgeObj = null;
    let localObj = null;

    try {
        if (window.AiubAndroidBridge && typeof window.AiubAndroidBridge.getNoticeStateJson === 'function') {
            const raw = window.AiubAndroidBridge.getNoticeStateJson();
            if (raw) bridgeObj = JSON.parse(raw);
        }
    } catch (_) {}

    try {
        const rawLocal = window.localStorage?.getItem(NOTICE_STORAGE_KEY);
        if (rawLocal) localObj = JSON.parse(rawLocal);
    } catch (_) {}

    const source = bridgeObj || localObj || {};
    return {
        readIds: normalizeList(source.readIds),
        clearedIds: normalizeList(source.clearedIds),
    };
}

export function saveNoticeState(state) {
    const clean = {
        readIds: normalizeList(state?.readIds),
        clearedIds: normalizeList(state?.clearedIds),
    };
    const json = JSON.stringify(clean);

    try {
        window.localStorage?.setItem(NOTICE_STORAGE_KEY, json);
    } catch (_) {}

    try {
        if (window.AiubAndroidBridge && typeof window.AiubAndroidBridge.setNoticeStateJson === 'function') {
            window.AiubAndroidBridge.setNoticeStateJson(json);
        }
    } catch (_) {}

    return clean;
}

export function computeNoticeMetrics(notices, state) {
    const readSet = new Set(state?.readIds || []);
    const clearedSet = new Set(state?.clearedIds || []);
    const visible = [];
    let unreadCount = 0;

    for (const n of notices) {
        const id = canonicalNoticeId(n.url, n.title, n.date);
        if (clearedSet.has(id)) continue;
        const isRead = readSet.has(id);
        if (!isRead) unreadCount++;
        visible.push({ ...n, id, isRead });
    }

    return { visible, unreadCount };
}

export function markNoticeRead(noticeId) {
    const id = noticeId.startsWith('http') ? canonicalNoticeId(noticeId) : noticeId;
    const state = loadNoticeState();
    if (!state.readIds.includes(id)) {
        state.readIds.push(id);
        return saveNoticeState(state);
    }
    return state;
}

export function markAllNoticesRead(notices) {
    const state = loadNoticeState();
    const readSet = new Set(state.readIds);
    for (const n of notices) {
        const id = canonicalNoticeId(n.url, n.title, n.date);
        readSet.add(id);
    }
    return saveNoticeState({
        readIds: Array.from(readSet),
        clearedIds: state.clearedIds,
    });
}

export function clearNoticesFromPanel(notices) {
    const state = loadNoticeState();
    const readSet = new Set(state.readIds);
    const clearedSet = new Set(state.clearedIds);
    for (const n of notices) {
        const id = canonicalNoticeId(n.url, n.title, n.date);
        readSet.add(id);
        clearedSet.add(id);
    }
    return saveNoticeState({
        readIds: Array.from(readSet),
        clearedIds: Array.from(clearedSet),
    });
}

export function syncBadgeToAndroid(unreadCount, notices) {
    try {
        if (window.AiubAndroidBridge && typeof window.AiubAndroidBridge.syncNoticesCache === 'function') {
            const payload = JSON.stringify({
                unreadCount,
                notices: (notices || []).slice(0, 20).map((n) => ({
                    id: canonicalNoticeId(n.url, n.title, n.date),
                    title: n.title,
                    date: n.date,
                    url: n.url,
                })),
            });
            window.AiubAndroidBridge.syncNoticesCache(payload);
        }
    } catch (_) {}
}

export function loadCachedNotices() {
    try {
        const raw = window.AiubAndroidBridge?.getCachedNoticesJson?.();
        const payload = typeof raw === 'string' ? JSON.parse(raw) : raw;
        if (!Array.isArray(payload?.notices)) return [];
        return payload.notices.map((item) => {
            const title = String(item?.title || '').trim();
            const date = String(item?.date || '').trim();
            const url = String(item?.url || '').trim();
            if (!title || !url) return null;
            return {
                id: canonicalNoticeId(url, title, date),
                title,
                date,
                url,
            };
        }).filter(Boolean).slice(0, 20);
    } catch (error) {
        console.warn('Cached notice feed unavailable:', error);
        return [];
    }
}

export async function scrapeNotices() {
    try {
        const response = await new Promise((resolve) => {
            chrome.runtime.sendMessage({ type: 'FETCH_NOTICES' }, (res) => {
                resolve(res);
            });
        });

        if (!response || !response.success) {
            throw new Error(response ? response.error : 'No response from background script');
        }

        const html = response.html;
        const notices = [];
        const blocks = html.split('class="notification"');

        for (let i = 1; i < blocks.length; i++) {
            const block = blocks[i];

            const dateMatch = block.match(/date-custom[^>]*>[\s\S]*?(\d+)[\s\S]*?([A-Za-z]+)(?:[\s\S]*?<span[^>]*>(\d{4})<\/span>)?/i);
            if (!dateMatch) continue;

            const day = dateMatch[1].trim();
            const month = dateMatch[2].trim();
            const year = dateMatch[3] ? dateMatch[3].trim() : new Date().getFullYear();

            let title = '';
            const h2Match = block.match(/<h2[^>]*title[^>]*>([^<]+)<\/h2>/i);
            if (h2Match) {
                title = h2Match[1].trim();
            } else {
                const divMatch = block.match(/notification-text[^>]*>\s*([^<]+)/i);
                if (divMatch) {
                    title = divMatch[1].trim();
                }
            }
            title = title
                .replace(/&amp;/g, '&')
                .replace(/&lt;/g, '<')
                .replace(/&gt;/g, '>')
                .replace(/&#39;/g, "'")
                .replace(/&quot;/g, '"')
                .replace(/\s+/g, ' ')
                .trim();

            let url = '';
            const linkMatch = block.match(/href="([^"]+)"/i);
            if (linkMatch) {
                url = linkMatch[1].trim();
            } else {
                const prevBlock = blocks[i - 1];
                const outerLinkMatch = prevBlock.match(/<a\s+[^>]*href="([^"]+)"[^>]*>\s*$/i);
                if (outerLinkMatch) {
                    url = outerLinkMatch[1].trim();
                }
            }

            if (url.startsWith('/')) {
                url = 'https://www.aiub.edu' + url;
            } else if (url.startsWith('http://')) {
                url = 'https://' + url.slice(7);
            }

            if (title && url) {
                notices.push({
                    id: canonicalNoticeId(url, title, `${day} ${month} ${year}`),
                    title,
                    date: `${day} ${month} ${year}`,
                    url,
                });
            }
        }

        return notices.length > 0 ? notices : loadCachedNotices();
    } catch (error) {
        console.warn('Notice refresh failed; using the locally cached feed when available:', error);
        return loadCachedNotices();
    }
}
