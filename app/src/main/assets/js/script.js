const icDir = `data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='%23F5A623'><path d='M10 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z'/></svg>`;
const icFile = `data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='%23717970'><path d='M14 2H6c-1.1 0-2 .9-2 2v16c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V8l-6-6zm4 18H6V4h7v5h5v11z'/></svg>`;
let currentRoot = '';
let currentFile = '';
let currentParent = '';
let longPressTimer = null;
let longPressTriggered = false;
let pendingDelFolder = null;
let warnToastTimer = null;
let danmakuMode = 1;
let danmakuSize = 25;
let dialogClosing = false;
let searchSeq = 0;
let searchShown = 0;
const SETTING_UPLOAD_DIR = 'WebHTV/Config';

function search() {
    const word = $('#keyword').val().trim();
    if (!word) { warnToast(t('请输入关键字')); return; }
    const seq = ++searchSeq;
    searchShown = 0;
    $('#searchResult').html('');
    renderSearchHint(t('搜寻中…'), true);
    $('#loadingToast').show();
    streamSearch(word, function (list, total) {
        if (seq !== searchSeq) return;
        if (list.length) {
            $('#loadingToast').hide();
            appendSearchItems(list);
            searchShown += list.length;
        }
        renderSearchHint(t('已找到 ') + total + t(' 条结果，持续搜寻中…'), true);
    }, function (res) {
        if (seq !== searchSeq) return;
        $('#loadingToast').hide();
        const total = (res && res.total) || searchShown;
        if (!total) renderSearchHint((res && res.msg) || t('没有搜寻到结果'), false);
        else renderSearchHint(t('找到 ') + total + t(' 条结果'), false);
    }, function (msg) {
        if (seq !== searchSeq) return;
        $('#loadingToast').hide();
        renderSearchHint(msg, false);
    });
}

/**
 * 与 App 内搜寻一致：站源逐个完成就立刻推送该批结果（NDJSON chunked），
 * 前端邊收邊显示，不必等全部站源逾時才一次性渲染。
 */
function streamSearch(word, onBatch, onDone, onFail) {
    const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
    const timer = setTimeout(function () { if (controller) controller.abort(); }, 45000);
    if (typeof fetch === 'function' && controller && typeof ReadableStream !== 'undefined') {
        fetch('/api/search', {
            method: 'POST',
            headers: { 'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8' },
            body: new URLSearchParams({ word: word, stream: '1' }).toString(),
            signal: controller.signal,
            cache: 'no-store'
        }).then(function (resp) {
            if (!resp.ok || !resp.body || !resp.body.getReader) throw new Error('HTTP ' + resp.status);
            const reader = resp.body.getReader();
            const decoder = new TextDecoder('utf-8');
            let buffer = '';
            function handleLine(line) {
                let data;
                try { data = JSON.parse(line); } catch (e) { return; }
                if (data.type === 'batch') onBatch(data.list || [], data.total || 0);
                else if (data.type === 'done') onDone(data);
                else if (data.type === 'error') onFail(data.msg || t('搜寻失败'));
            }
            function pump() {
                return reader.read().then(function (result) {
                    if (result.done) {
                        buffer += decoder.decode();
                        if (buffer.trim()) handleLine(buffer.trim());
                        return;
                    }
                    buffer += decoder.decode(result.value, { stream: true });
                    let idx;
                    while ((idx = buffer.indexOf('\n')) >= 0) {
                        const line = buffer.slice(0, idx).trim();
                        buffer = buffer.slice(idx + 1);
                        if (line) handleLine(line);
                    }
                    return pump();
                });
            }
            return pump();
        }).catch(function () {
            onFail(t('搜寻失败，请稍后重试'));
        }).finally(function () { clearTimeout(timer); });
        return controller;
    }
    clearTimeout(timer);
    // 舊 WebView 不支援流式读取時退回一次性 JSON。
    $.ajax({ url: '/api/search', type: 'post', data: { word }, timeout: 45000, cache: false })
        .done(function (res) {
            if (res && res.code < 0) onFail(res.msg || t('搜寻失败'));
            else onDone(res || {});
        })
        .fail(function () { onFail(t('搜寻失败，请稍后重试')); });
    return null;
}

function openSearchResult(el) {
    if (!el || !el.dataset) return;
    $.ajax({
        url: '/api/detail',
        type: 'post',
        data: {
            vod_id: el.dataset.id || '',
            site_key: el.dataset.site || '',
            vod_name: el.dataset.name || '',
            token: el.dataset.token || ''
        },
        timeout: 20000,
        cache: false
    }).done(function (res) {
        warnToast((res && res.msg) || t('已在设备上打开详情'));
    }).fail(function () {
        warnToast(t('打开失败，请稍后重试'));
    });
}

function renderSearchResult(res) {
    const list = (res && res.list) || [];
    if (res && res.code < 0) { renderSearchHint(res.msg || t('搜寻失败'), false); return; }
    if (!list.length) { renderSearchHint((res && res.msg) || t('没有搜寻到结果'), false); return; }
    $('#searchResult').html('');
    appendSearchItems(list);
    renderSearchHint(t('找到 ') + list.length + t(' 条结果'), false);
}

function appendSearchItems(list) {
    if (!list || !list.length) return;
    const html = list.map(function (item) {
        const name = escHtml(item.vod_name || '');
        const remark = escHtml(item.vod_remarks || '');
        const site = escHtml(item.site || '');
        const pic = item.vod_pic ? `<img class="search-pic" src="${escHtml(item.vod_pic)}" alt="" onerror="this.style.display='none'" />` : '';
        const attrs = `data-id="${escHtml(item.vod_id || '')}" data-site="${escHtml(item.site_key || '')}" data-name="${escHtml(item.vod_name || '')}" data-token="${escHtml(item.token || '')}" onclick="openSearchResult(this)"`;
        return `<div class="file-item" ${attrs}>
        <div class="file-main">
        ${pic}
        <div class="file-info">
        <div class="file-name">${name}</div>
        <div class="file-time">${remark}${site ? ' · ' + site : ''}</div>
        </div>
        </div>
        </div>`;
    }).join('');
    $('#searchResult').append(html);
}

function renderSearchHint(text, loading) {
    $('#searchHint').text(text).toggleClass('loading', !!loading);
}

function push() {
    const url = $('#push_url').val().trim();
    if (!url) { warnToast(t('请输入播放网址...')); return; }
    if (LanSecure.isHttpsApkUrl(url)) {
        warnToast(t('正在发送…'));
        LanSecure.pushApkUrl(url, null, () => warnToast(t('APK 推送已发送')), msg => warnToast(msg));
        return;
    }
    doAction('push', { url });
}

function setting() {
    const text = $('#setting_text').val().trim();
    const name = $('#setting_name').val().trim();
    if (!text) { warnToast(t('请填写接口地址')); return; }
    doAction('setting', { text, name }, () => warnToast(t('线路已设置并生效')));
}

let pickerPath = '';
let pickerParent = '';
let pickerSelected = null;
let pickerOnPick = null;
let pickerApi = null;

function chooseSettingLocalFile() {
    pickerApi = fileUrl;
    pickerSelected = null;
    pickerOnPick = function (path) {
        $('#setting_text').val('file://' + path);
        if (!$('#setting_name').val().trim()) $('#setting_name').val(path.split('/').pop().replace(/\.[^.]+$/, ''));
        warnToast(t('已选择本地文件'));
    };
    openDialog('deviceFilePicker');
    listPickerFiles('');
}

function listPickerFiles(path) {
    path = path || '';
    $('#pickerList').html(t('<div class="picker-empty">读取中…</div>'));
    $.ajax({ url: (pickerApi || fileUrl)(path), dataType: 'text', cache: false })
        .done(function (res) {
            let info;
            try { info = JSON.parse(res); }
            catch (e) { $('#pickerList').html(t('<div class="picker-empty">响应格式错误</div>')); return; }
            pickerPath = path;
            pickerParent = info.parent === '.' ? '' : (info.parent || '');
            renderPicker(info.files || []);
        })
        .fail(function () { $('#pickerList').html(t('<div class="picker-empty">加载失败</div>')); });
}

function renderPicker(files) {
    const parts = pickerPath.split('/').filter(Boolean);
    let crumbs = '<span class="crumb" onclick="listPickerFiles(\'\')">/</span>';
    parts.forEach(function (part, i) {
        const p = parts.slice(0, i + 1).join('/');
        crumbs += '<span>/</span><span class="crumb" onclick="listPickerFiles(\'' + escPath(p) + '\')">' + escHtml(part) + '</span>';
    });
    $('#pickerPath').html(crumbs);
    const rows = [];
    if (pickerPath) rows.push(`<div class="picker-item" onclick="listPickerFiles('${escPath(pickerParent)}')"><img class="file-icon" src="${icDir}" alt=""><span class="picker-name">..</span></div>`);
    files.forEach(function (node) {
        const ep = escPath(node.path);
        const cls = pickerSelected === node.path ? ' selected' : '';
        const icon = node.dir ? icDir : icFile;
        const meta = node.dir ? '' : '<span class="picker-meta">' + escHtml(pickerSize(node.size)) + '</span>';
        rows.push(`<div class="picker-item${cls}" onclick="pickDeviceFile('${ep}',${node.dir ? 1 : 0},this)"><img class="file-icon" src="${icon}" alt=""><span class="picker-name">${escHtml(node.name)}</span>${meta}</div>`);
    });
    $('#pickerList').html(rows.length ? rows.join('') : t('<div class="picker-empty">暂无文件</div>'));
}

function pickerSize(size) {
    const n = Number(size || 0);
    if (n < 1024) return n + ' B';
    if (n < 1048576) return (n / 1024).toFixed(1) + ' KB';
    return (n / 1048576).toFixed(1) + ' MB';
}

function pickDeviceFile(path, isDir, el) {
    if (isDir) { listPickerFiles(path); return; }
    pickerSelected = path;
    $('.picker-item').removeClass('selected');
    $(el).addClass('selected');
}

function confirmDeviceFilePicker() {
    if (!pickerSelected) { warnToast(t('请先选择一个文件')); return; }
    const path = pickerSelected;
    closeDialog('deviceFilePicker');
    if (pickerOnPick) pickerOnPick(path);
}

function sendDanmaku() {
    const text = $('#danmaku_text').val().trim();
    if (!text) return;
    doAction('danmaku', { text: `[0.0,${danmakuMode},${danmakuSize},16777215]${text}` });
    $('#danmaku_text').val('');
}

function showDanmakuModeDialog() {
    $('#danmakuModeDialog .md-dialog-list-item').removeClass('active');
    $(`#danmakuModeDialog .md-dialog-list-item[data-val="${danmakuMode}"]`).addClass('active');
    openDialog('danmakuModeDialog');
}

function setDanmakuMode(val, label) {
    danmakuMode = val;
    $('#danmaku_mode_label').text(label);
    closeDialog('danmakuModeDialog');
}

function showDanmakuSizeDialog() {
    $('#danmakuSizeDialog .md-dialog-list-item').removeClass('active');
    $(`#danmakuSizeDialog .md-dialog-list-item[data-val="${danmakuSize}"]`).addClass('active');
    openDialog('danmakuSizeDialog');
}

function setDanmakuSize(val, label) {
    danmakuSize = val;
    $('#danmaku_size_label').text(label);
    closeDialog('danmakuSizeDialog');
}

function doAction(action, kv, done) {
    LanSecure.request('/action', { ...kv, do: action },
        () => { if (done) done(); },
        msg => warnToast(msg || t('设置失败')));
}

function openDialog(id) {
    $('#' + id).show();
    history.pushState({ dialog: id }, '');
}

function closeDialog(id) {
    dialogClosing = true;
    $('#' + id).hide();
    history.back();
}

function startLongPress(callback) {
    longPressTriggered = false;
    longPressTimer = setTimeout(() => {
        longPressTriggered = true;
        callback();
    }, 500);
}

function cancelLongPress() {
    if (longPressTimer) { clearTimeout(longPressTimer); longPressTimer = null; }
}

function escPath(s) {
    return s.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/\\/g, '\\\\').replace(/'/g, "\\'");
}

function escHtml(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}

function fileUrl(path, download = false) {
    const encoded = path.split('/').map(encodeURIComponent).join('/');
    return '/file' + encoded + (download ? '?download=1' : '');
}

function buildParentItem() {
    return `<div class="file-item">
    <a class="file-main" href="javascript:void(0)" onclick="history.back()">
    <img class="file-icon" src="${icDir}" alt="">
    <div class="file-info"><div class="file-name">..</div></div>
    </a>
    </div>`;
}

function buildDirItem(name, time, path) {
    const ep = escPath(path);
    return `<div class="file-item">
    <a class="file-main" href="javascript:void(0)" ontouchstart="startLongPress(()=>showDelFolderDialog('${ep}',currentRoot))" ontouchmove="cancelLongPress()" ontouchend="cancelLongPress()" oncontextmenu="return false" onclick="if(!longPressTriggered)listFile('${ep}',true)">
    <img class="file-icon" src="${icDir}" alt="">
    <div class="file-info"><div class="file-name">${escHtml(name)}</div><div class="file-time">${escHtml(time)}</div></div>
    </a>
    <button class="file-action danger" type="button" onclick="showDelFolderDialog('${ep}',currentRoot)">${t('删除')}</button>
    </div>`;
}

function buildFileItem(name, time, path) {
    const ep = escPath(path);
    return `<div class="file-item">
    <a class="file-main" href="javascript:void(0)" ontouchstart="startLongPress(()=>showDelFileDialog('${ep}'))" ontouchmove="cancelLongPress()" ontouchend="cancelLongPress()" oncontextmenu="return false" onclick="if(!longPressTriggered)selectFile('${ep}')">
    <img class="file-icon" src="${icFile}" alt="">
    <div class="file-info"><div class="file-name">${escHtml(name)}</div><div class="file-time">${escHtml(time)}</div></div>
    </a>
    <button class="file-action" type="button" onclick="downloadPath('${ep}')">${t('下载')}</button>
    <button class="file-action danger" type="button" onclick="showDelFileDialog('${ep}')">${t('删除')}</button>
    </div>`;
}

function addFile(node) {
    $('#file_list').append(node);
}

function selectFile(path) {
    currentFile = path;
    $("#fileUrl").text("file:/" + path);
    openDialog('fileInfoDialog');
}

function pushFile(yes) {
    closeDialog('fileInfoDialog');
    if (yes === 1) doAction('file', { path: "file:/" + currentFile });
}

function downloadFile() {
    closeDialog('fileInfoDialog');
    downloadPath(currentFile);
}

function downloadPath(path) {
    if (!path) return;
    const a = document.createElement('a');
    a.href = fileUrl(path, true);
    a.download = path.split('/').filter(Boolean).pop() || 'download';
    document.body.appendChild(a);
    a.click();
    a.remove();
}

function listFile(path, addHistory = false) {
    const loadingTimer = setTimeout(() => $('#loadingToast').show(), 200);
    $.get(fileUrl(path), function (res) {
        clearTimeout(loadingTimer);
        let info;
        try {
            info = JSON.parse(res);
        } catch (e) {
            $('#loadingToast').hide();
            warnToast(t('回应格式错误'));
            return;
        }
        const parent = info.parent;
        currentRoot = path;
        currentParent = parent;
        $('#filePath').text(path || '/');
        const array = info.files;
        if (path === '' && array.length === 0) warnToast(t('可能没有存储权限'));
        $('#file_list').html('');
        if (parent !== '.') addFile(buildParentItem());
        array.forEach(node => {
            if (node.dir === 1) addFile(buildDirItem(node.name, node.time, node.path));
            else addFile(buildFileItem(node.name, node.time, node.path));
        });
        if (addHistory) history.pushState(path, '');
        $('#loadingToast').hide();
    }).fail(function () {
        clearTimeout(loadingTimer);
        $('#loadingToast').hide();
        warnToast(t('载入失败'));
    });
}

function uploadFile() {
    $('#file_uploader').click();
}

function onFileSelected() {
    const files = $('#file_uploader')[0].files;
    if (files.length === 0) return;
    const tip = Array.from(files).map(f => f.name).join(', ');
    $('#uploadTipContent').text(tip);
    openDialog('uploadTip');
}

function confirmUpload(yes) {
    closeDialog('uploadTip');
    if (yes !== 1) return;
    const files = $('#file_uploader')[0].files;
    if (files.length === 0) return;
    const formData = new FormData();
    formData.append('path', currentRoot);
    Array.from(files).forEach((f, i) => formData.append('files-' + i, f));
    $('#loadingToast').show();
    $.ajax({
        url: '/upload',
        type: 'post',
        data: formData,
        processData: false,
        contentType: false,
        complete: function () {
            $('#loadingToast').hide();
            $('#file_uploader').val('');
            listFile(currentRoot);
        }
    });
}

function showNewFolderDialog() {
    openDialog('newFolder');
}

function confirmNewFolder(yes) {
    closeDialog('newFolder');
    const name = $('#newFolderContent').val().trim();
    $('#newFolderContent').val('');
    if (yes !== 1 || name.length === 0) return;
    $('#loadingToast').show();
    $.post('/newFolder', { path: currentRoot, name }, function () {
        $('#loadingToast').hide();
        listFile(currentRoot);
    }).fail(function () {
        $('#loadingToast').hide();
        warnToast(t('新增失败'));
    });
}

function showDelFolderDialog(path, refreshPath) {
    pendingDelFolder = { path, refreshPath };
    $('#delFolderContent').text(t('是否删除 ') + path);
    openDialog('delFolder');
}

function confirmDelFolder(yes) {
    closeDialog('delFolder');
    if (yes !== 1 || !pendingDelFolder) { pendingDelFolder = null; return; }
    const { path, refreshPath } = pendingDelFolder;
    pendingDelFolder = null;
    $('#loadingToast').show();
    $.post('/delFolder', { path }, function () {
        $('#loadingToast').hide();
        listFile(refreshPath);
    }).fail(function () {
        $('#loadingToast').hide();
        warnToast(t('删除失败'));
    });
}

function showDelFileDialog(path) {
    currentFile = path;
    $('#delFileContent').text(t('是否删除 ') + path);
    openDialog('delFile');
}

function confirmDelFile(yes) {
    closeDialog('delFile');
    if (yes !== 1) return;
    $('#loadingToast').show();
    $.post('/delFile', { path: currentFile }, function () {
        $('#loadingToast').hide();
        listFile(currentRoot);
    }).fail(function () {
        $('#loadingToast').hide();
        warnToast(t('删除失败'));
    });
}

function warnToast(msg) {
    $('#warnToastContent').text(msg);
    $('#warnToast').show();
    if (warnToastTimer) clearTimeout(warnToastTimer);
    warnToastTimer = setTimeout(() => { $('#warnToast').hide(); warnToastTimer = null; }, 1000);
}

function showPanel(id) {
    for (let i = 1; i <= 5; i++) {
        document.getElementById('panel' + i).classList.toggle('active', i === id);
        document.getElementById('tab' + i).classList.toggle('active', i === id);
    }
    if (id === 5 && document.getElementById('file_list').innerHTML === '') listFile('');
}

const tab = parseInt(new URLSearchParams(window.location.search).get('tab')) || 1;
history.replaceState(null, '');
showPanel(tab);

window.addEventListener('popstate', function () {
    if (dialogClosing) { dialogClosing = false; return; }
    const visible = $('.md-dialog-overlay:visible');
    if (visible.length) { visible.first().hide(); return; }
    listFile(currentParent);
});

$(function () {
    $('#keyword').on('keydown', function (e) { if (e.key === 'Enter') { this.blur(); search(); } });
    $('#push_url').on('keydown', function (e) { if (e.key === 'Enter') { this.blur(); push(); } });
    $('#danmaku_text').on('keydown', function (e) { if (e.key === 'Enter') { this.blur(); sendDanmaku(); } });
    $('#setting_name, #setting_text').on('keydown', function (e) { if (e.key === 'Enter') { this.blur(); setting(); } });
    $('#newFolderContent').on('keydown', function (e) { if (e.key === 'Enter') { this.blur(); confirmNewFolder(1); } });
});
