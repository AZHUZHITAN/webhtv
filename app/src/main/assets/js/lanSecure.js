/* WebHTV 安全局域网通道：浏览器端复用官方 HTTPS + 8 位配对码流程。
 * 明文 9978 端口只提供只读页面与只读接口；/action、/manage/action、/manage/sync/start
 * 必须在 port+1000 的 TLS 控制端口携带 X-WebHTV-Device / X-WebHTV-Credential 调用。
 * 凭据只保存在浏览器 localStorage，绝不通过明文 HTTP 发送。 */
(function (global) {
    const PORT_OFFSET = 1000;
    const FIRST_HTTP_PORT = 9978;
    const LAST_HTTP_PORT = 9998;
    const DEVICE_KEY = 'webhtv_lan_device_id';
    const CRED_PREFIX = 'webhtv_lan_cred_';
    let active = null;
    let overlay = null;
    let ensurePending = false;

    function t(key) { return global.t ? global.t(key) : key; }

    function secureBase(base) {
        let url;
        try { url = new URL(base || location.href); } catch (e) { return ''; }
        if (url.protocol === 'https:') return url.origin;
        const port = Number(url.port || 80);
        if (port < FIRST_HTTP_PORT || port > LAST_HTTP_PORT) return '';
        return 'https://' + url.hostname + ':' + (port + PORT_OFFSET);
    }

    function browserDeviceId() {
        let id = '';
        try { id = localStorage.getItem(DEVICE_KEY) || ''; } catch (e) {}
        if (!/^[A-Za-z0-9_-]{1,128}$/.test(id)) {
            id = 'web-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10);
            try { localStorage.setItem(DEVICE_KEY, id); } catch (e) {}
        }
        return id;
    }

    function loadCred(uuid) {
        try {
            const raw = localStorage.getItem(CRED_PREFIX + uuid);
            if (!raw) return null;
            const data = JSON.parse(raw);
            return /^[A-Za-z0-9_-]{43}$/.test(data.credential || '') ? data : null;
        } catch (e) { return null; }
    }

    function saveCred(uuid, credential, fingerprint) {
        try { localStorage.setItem(CRED_PREFIX + uuid, JSON.stringify({ credential, fingerprint })); } catch (e) {}
    }

    function clearCred(uuid) {
        try { localStorage.removeItem(CRED_PREFIX + uuid); } catch (e) {}
    }

    function headers(extra) {
        return Object.assign({ 'x-webhtv-device': browserDeviceId() }, extra || {});
    }

    function readText(response) {
        return response.text().then(body => ({ status: response.status, body: body || '' }));
    }

    function ensureDialog() {
        if (overlay && overlay.parentNode) return overlay;
        overlay = document.createElement('div');
        overlay.id = 'lanSecureDialog';
        overlay.className = 'md-dialog-overlay';
        overlay.innerHTML = `<div class="md-dialog picker-dialog">
            <div class="md-dialog-title" data-i18n="安全通道配对">安全通道配对</div>
            <div class="md-dialog-body">
                <div id="lanSecureStatus" class="picker-empty"></div>
                <div id="lanSecureFingerprint" class="picker-path"></div>
                <div id="lanSecureCertHint" class="picker-empty"></div>
                <div id="lanSecureError" class="field-error"></div>
                <div class="md-field"><input id="lanSecureCode" class="md-input" type="text" inputmode="numeric" maxlength="8" autocomplete="off" /></div>
            </div>
            <div class="md-dialog-actions">
                <button id="lanSecureCancel" class="md-dialog-btn" type="button" data-i18n="取消">取消</button>
                <button id="lanSecureRetry" class="md-dialog-btn" type="button" data-i18n="重新检测证书">重新检测证书</button>
                <button id="lanSecureSubmit" class="md-dialog-btn" type="button" data-i18n="确定">确定</button>
            </div>
        </div>`;
        document.body.appendChild(overlay);
        if (global.I18N) global.I18N.apply(overlay);
        document.getElementById('lanSecureCancel').onclick = () => cancelPair();
        document.getElementById('lanSecureRetry').onclick = () => retryProbe();
        document.getElementById('lanSecureSubmit').onclick = () => submitPair();
        document.getElementById('lanSecureCode').addEventListener('keydown', e => {
            if (e.key === 'Enter') { e.preventDefault(); submitPair(); }
        });
        return overlay;
    }

    function openSecureLink(base) {
        const url = secureBase(base) + '/lan/fingerprint';
        return `<a href="${url}" target="_blank" rel="noopener" style="color:var(--md-primary);text-decoration:underline">${t('打开安全通道并信任证书')}</a>`
            + `<div class="picker-path" style="word-break:break-all;user-select:text">${url}</div>`;
    }

    function probePair(base) {
        const fp = document.getElementById('lanSecureFingerprint');
        const error = document.getElementById('lanSecureError');
        if (!fp) return;
        fp.textContent = t('正在读取设备证书指纹…');
        fetch(base + '/lan/fingerprint', { cache: 'no-store' })
            .then(r => r.ok ? r.text() : Promise.reject(new Error('fingerprint')))
            .then(value => {
                if (active && active.base === base) {
                    fp.textContent = t('证书指纹') + '：' + value.replace(/(.{4})/g, '$1 ').trim();
                    if (error) error.textContent = t('证书已信任，请输入 8 位配对码');
                }
            })
            .catch(() => {
                if (active && active.base === base) fp.textContent = t('无法读取证书指纹，请先打开安全通道并信任证书');
            });
    }

    function retryProbe() {
        if (active) probePair(active.base);
    }

    function showPair(base, uuid, message, onReady, onFail) {
        active = { base, uuid, onReady, onFail };
        ensureDialog();
        overlay.style.display = 'flex';
        const status = document.getElementById('lanSecureStatus');
        const cert = document.getElementById('lanSecureCertHint');
        const error = document.getElementById('lanSecureError');
        const fp = document.getElementById('lanSecureFingerprint');
        const code = document.getElementById('lanSecureCode');
        const submit = document.getElementById('lanSecureSubmit');
        status.textContent = t('请在设备上打开 设置 → 局域网控制授权，启用接收与敏感写入并生成 8 位配对码');
        cert.innerHTML = t('如首次访问提示证书不受信任，请先') + ' ' + openSecureLink(base);
        error.textContent = message || '';
        fp.textContent = t('正在读取设备证书指纹…');
        code.value = '';
        submit.disabled = false;
        probePair(base);
        code.focus();
    }

    function cancelPair() {
        const current = active;
        active = null;
        ensurePending = false;
        if (overlay) overlay.style.display = 'none';
        if (current && current.onFail) current.onFail(t('已取消安全通道配对'));
    }

    function submitPair() {
        const current = active;
        if (!current) return;
        const code = document.getElementById('lanSecureCode').value.trim();
        const error = document.getElementById('lanSecureError');
        const submit = document.getElementById('lanSecureSubmit');
        if (!/^[0-9]{8}$/.test(code)) {
            error.textContent = t('请输入 8 位数字配对码');
            return;
        }
        error.textContent = t('正在配对…');
        submit.disabled = true;
        fetch(current.base + '/lan/pair', {
            method: 'POST',
            headers: headers({ 'content-type': 'text/plain' }),
            body: code,
            cache: 'no-store'
        }).then(readText).then(res => {
            if (res.status !== 200 || !/^[A-Za-z0-9_-]{43}$/.test(res.body.trim())) {
                error.textContent = res.body === 'LAN access disabled' ? t('设备未开启局域网控制授权')
                    : res.body === 'pairing code rejected' ? t('配对码错误或已失效，请重新生成')
                    : t('配对失败，请检查设备授权设置');
                submit.disabled = false;
                return;
            }
            const credential = res.body.trim();
            active = null;
            if (overlay) overlay.style.display = 'none';
            const finish = uuid => {
                if (uuid) saveCred(uuid, credential, '');
                current.onReady(uuid || current.uuid, credential, current.base);
            };
            if (current.uuid) finish(current.uuid);
            else fetch(current.base + '/lan/info', { cache: 'no-store' })
                .then(r => r.ok ? r.text() : Promise.reject(new Error('info')))
                .then(text => finish(text.trim()))
                .catch(() => finish(''));
        }).catch(() => {
            error.textContent = t('无法连接安全通道，请先打开上方链接并信任证书');
            submit.disabled = false;
        });
    }

    function ensurePaired(base, targetBase, onReady, onFail, forcePair) {
        // 并发去重：配对弹窗已打开或探测进行中时忽略新的触发，
        // 避免多个请求同时弹配对框/反复重建导致的界面闪烁。
        if (active || ensurePending) return;
        const secure = secureBase(targetBase) || secureBase(base);
        if (!secure) { onFail(t('当前页面不支持安全通道')); return; }
        ensurePending = true;
        const release = () => { ensurePending = false; };
        fetch(secure + '/lan/info', { cache: 'no-store' }).then(readText).then(res => {
            release();
            if (res.status !== 200 || !/^[A-Za-z0-9_-]{1,128}$/.test(res.body.trim())) {
                showPair(secure, '', t('无法连接安全通道，请先打开上方链接并信任证书'), onReady, onFail);
                return;
            }
            const uuid = res.body.trim();
            const saved = forcePair ? null : loadCred(uuid);
            if (saved) { onReady(uuid, saved.credential, secure); return; }
            showPair(secure, uuid, '', onReady, onFail);
        }).catch(() => {
            release();
            showPair(secure, '', t('无法连接安全通道，请先打开上方链接并信任证书'), onReady, onFail);
        });
    }

    function request(actionPath, params, onDone, onFail, targetBase) {
        const data = Object.assign({}, params || {});
        const action = data.do;
        delete data.do;
        let query = actionPath;
        if (actionPath === '/action' && action) query += '?do=' + encodeURIComponent(action);
        const body = new URLSearchParams();
        Object.keys(data).forEach(key => {
            if (data[key] !== undefined && data[key] !== null) body.append(key, String(data[key]));
        });
        const send = (uuid, credential, secure, retry) => {
            fetch(secure + query, {
                method: 'POST',
                headers: headers({ 'x-webhtv-credential': credential, 'content-type': 'application/x-www-form-urlencoded; charset=UTF-8' }),
                body: body.toString(),
                cache: 'no-store'
            }).then(readText).then(res => {
                if (res.status === 403 && !retry) {
                    clearCred(uuid);
                    const message = res.body === 'LAN access disabled' ? t('设备未开启局域网控制授权')
                        : res.body === 'local API write disabled' ? t('设备未允许敏感写入')
                        : t('设备授权已失效，请重新配对');
                    showPair(secure, uuid, message, (u, c, s) => send(u, c, s, true), onFail);
                    return;
                }
                if (!res.ok) { onFail(res.body || ('HTTP ' + res.status)); return; }
                onDone(res.body);
            }).catch(() => showPair(secure, uuid, t('无法连接安全通道，请先打开上方链接并信任证书'),
                (u, c, s) => send(u || uuid, c, s, true), onFail));
        };
        ensurePaired(location.href, targetBase,
            (uuid, credential, secure) => send(uuid, credential, secure, false),
            onFail, false);
    }

    function isHttpsApkUrl(value) {
        try {
            const url = new URL(String(value || '').trim());
            if (url.protocol !== 'https:' || url.username || url.password) return false;
            return /\.apk(?:[?#].*)?$/i.test(url.pathname);
        } catch (e) { return false; }
    }

    /** 与 App 内「HTTPS 网盘推送」一致：把 HTTPS APK 链接交给接收端下载并弹出系统安装确认。 */
    function pushApkUrl(url, targetBase, done, fail) {
        const base = targetBase || location.origin;
        fetch(base.replace(/\/+$/, '') + '/device', { cache: 'no-store' })
            .then(r => r.text())
            .then(text => {
                const device = JSON.parse(text);
                request('/action', { do: 'apk_url', device: JSON.stringify(device), url }, done, fail, targetBase);
            })
            .catch(() => fail(t('无法读取设备信息')));
    }

    function openSecurePage(path) {
        const url = secureBase() + (path || '/');
        if (url) window.open(url, '_blank', 'noopener');
        else alert(t('当前页面不支持安全通道'));
    }

    function initBadge() {
        const base = secureBase();
        if (!base) return;
        if (document.getElementById('lanSecureBadge')) return;
        const badge = document.createElement('button');
        badge.id = 'lanSecureBadge';
        badge.type = 'button';
        badge.className = 'lan-secure-badge';
        badge.textContent = t('安全通道') + '：' + t('未配对');
        badge.onclick = () => ensurePaired(location.href, null,
            (uuid, credential) => {
                badge.textContent = t('安全通道') + '：' + t('已配对');
                if (global.warnToast) global.warnToast(t('已配对'));
            },
            msg => {
                if (global.warnToast) global.warnToast(msg);
                else alert(msg);
            });
        // 放进页面正常文档流：管理页放到顶栏操作区，首页在内容区上方单独占一行，
        // 不再用 fixed 悬浮在右下角遮挡底部导航/确定按钮或设置项。
        const actions = document.querySelector('.manage-top-actions');
        if (actions) {
            actions.insertBefore(badge, actions.firstChild);
            return;
        }
        const app = document.getElementById('app');
        if (!app) return;
        const bar = document.createElement('div');
        bar.className = 'lan-secure-bar';
        bar.appendChild(badge);
        app.insertBefore(bar, app.firstChild);
    }

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', initBadge);
    else initBadge();

    global.LanSecure = {
        secureBase, request, ensurePaired, cancelPair, submitPair, openSecurePage,
        isHttpsApkUrl, pushApkUrl,
        status: () => !!secureBase()
    };
})(window);
