import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';
import assert from 'node:assert/strict';
import {test} from 'node:test';

const template = readFileSync(new URL('../../main/resources/templates/dashboard/print-jobs/allocation.html', import.meta.url), 'utf8');
const source = template.match(/<script th:inline="javascript">([\s\S]*?)<\/script>/)[1];

function page(response = {ok: true, json: async () => true}, secure = true, filamentResponse) {
    const requests = [];
    const alerts = [];
    const elements = new Map();
    const values = {
        spoolMutationMode: 'replace', spoolMutationFilamentId: '3', selectedSpoolId: '7',
        spoolMutationGrams: '25.4', replaceSourceFilamentId: '3', targetFilamentId: '4'
    };
    let reloads = 0;
    let hides = 0;
    const context = {
        Headers, console, window: {location: {pathname: '/printers/printer-1/print-jobs/allocation/42'}},
        alert: message => alerts.push(message), confirm: () => true,
        document: {
            getElementById(id) {
                if (!elements.has(id)) elements.set(id, {value: values[id], max: '25.4', addEventListener() {}});
                return elements.get(id);
            },
            querySelector: selector => secure ? {content: selector.includes('_csrf_header') ? 'X-CSRF-TOKEN' : 'synthetic-token'} : null,
            addEventListener() {}
        },
        fetch: async (url, options) => {
            if (url.includes('/allocations/filaments')) {
                if (filamentResponse instanceof Error) throw filamentResponse;
                return filamentResponse;
            }
            // Leave the initial page load pending; mutations reload through the stub below.
            if (options.method !== 'POST') return new Promise(() => {});
            requests.push({url, options});
            if (response instanceof Error) throw response;
            return response;
        },
        reloaded: () => ++reloads,
        hidden: () => ++hides
    };
    context.location = context.window.location;
    runInNewContext(source + `
        loadAllocation = async () => reloaded();
        spoolMutationModal = {hide: hidden};
        replaceFilamentModal = {hide: hidden, show() {}};
    `, context);
    return {context, requests, alerts, elements, reloads: () => reloads, hides: () => hides};
}

test('replacement loads other filaments and submits the selected option', async () => {
    const ui = page(undefined, true, {ok: true, json: async () => [
        {id: 3, fullId: 'Source'}, {id: 4, fullId: 'PLA Black', colorHex: '#000000', colorName: 'Black'}
    ]});
    await ui.context.openReplaceFilamentModal(3);
    const menu = ui.elements.get('filamentDropdownMenu').innerHTML;
    assert.match(menu, /PLA Black/);
    assert.doesNotMatch(menu, /Source/);
    assert.equal(ui.elements.get('targetFilamentId').value, '');
    ui.context.selectFilament(4, 'PLA Black', '#000000', 'Black');
    // DOM input values are strings in the browser.
    ui.elements.get('targetFilamentId').value = String(ui.elements.get('targetFilamentId').value);
    await ui.context.submitFilamentReplace();
    assert.match(ui.requests[0].url, /sourceFilamentId=3&targetFilamentId=4/);
    assert.equal(ui.reloads(), 1);
});

test('replacement explains an empty catalog', async () => {
    const ui = page(undefined, true, {ok: true, json: async () => [{id: 3, fullId: 'Source'}]});
    await ui.context.openReplaceFilamentModal(3);
    assert.equal(ui.elements.get('filamentDropdownMenu').innerHTML, 'No other filaments available.');
});

test('replacement reports catalog failures and clears a previous selection', async () => {
    for (const response of [
        {ok: false, status: 500}, {ok: true, redirected: true},
        {ok: true, json: async () => { throw new SyntaxError('Invalid JSON'); }},
        new Error('Network failure')
    ]) {
        const ui = page(undefined, true, response);
        await ui.context.openReplaceFilamentModal(3);
        assert.match(ui.elements.get('filamentDropdownMenu').textContent, /Failed to load filaments/);
        assert.equal(ui.elements.get('targetFilamentId').value, '');
        await ui.context.submitFilamentReplace();
        assert.equal(ui.requests.length, 0);
        assert.deepEqual(ui.alerts, ['Please select filament']);
    }
});

const actions = {
    rerun: ui => ui.context.rerunAllocation(3),
    'replace-spool': ui => ui.context.submitSpoolMutation(),
    'add-spool': ui => {
        ui.context.document.getElementById('spoolMutationMode').value = 'add';
        return ui.context.submitSpoolMutation();
    },
    'replace-filament': ui => ui.context.submitFilamentReplace(),
    finalize: ui => ui.context.finalizeReconciliation()
};

test('allocation template renders optional server CSRF metadata', () => {
    assert.match(template, /name="_csrf" th:if="\$\{_csrf != null\}" th:content="\$\{_csrf.token\}"/);
    assert.match(template, /name="_csrf_header" th:if="\$\{_csrf != null\}" th:content="\$\{_csrf.headerName\}"/);
});

for (const [endpoint, action] of Object.entries(actions)) {
    test(`${endpoint} sends CSRF and succeeds in secure mode`, async () => {
        const ui = page();
        await action(ui);
        assert.equal(ui.requests.length, 1);
        const {url, options} = ui.requests[0];
        assert.match(url, new RegExp(`/allocations/${endpoint}\\?jobId=42`));
        assert.equal(options.headers.get('X-CSRF-TOKEN'), 'synthetic-token');
        if (endpoint === 'finalize') {
            assert.match(ui.context.window.location.href, /\/print-jobs$/);
        } else {
            assert.equal(ui.reloads(), 1);
            assert.equal(ui.alerts.length, 0);
        }
    });

    test(`${endpoint} reports rejection without presenting success or retrying`, async () => {
        for (const response of [
            {ok: false, status: 403}, {ok: false, status: 500},
            {ok: true, redirected: true}, new Error('synthetic network failure')
        ]) {
            const ui = page(response);
            await action(ui);
            assert.equal(ui.requests.length, 1);
            assert.equal(ui.reloads(), 0);
            assert.equal(ui.hides(), 0);
            assert.equal(ui.alerts.length, 1);
            assert.match(ui.alerts[0], /^Failed to /);
            assert.equal(ui.context.window.location.href, undefined);
            if (endpoint === 'finalize') assert.equal(ui.elements.get('finalizeBtn').disabled, false);
        }
    });
}

test('Home allocation works without CSRF metadata', async () => {
    const ui = page(undefined, false);
    await actions.rerun(ui);
    assert.equal(ui.requests[0].options.headers.has('X-CSRF-TOKEN'), false);
    assert.equal(ui.reloads(), 1);
});

test('unresolved finalization restores the button for another attempt', async () => {
    const ui = page({ok: true, json: async () => false});
    await actions.finalize(ui);
    assert.equal(ui.elements.get('finalizeBtn').disabled, false);
    assert.match(ui.alerts[0], /still unresolved/);
    assert.equal(ui.context.window.location.href, undefined);
});
