// Run after OAuthTests.exe: node BrowserFillTests.js
// Synthetic DOM fixtures exercise the exact script emitted by the application.
const vm = require('node:vm');
const fs = require('node:fs');
const assert = require('node:assert/strict');
let passed = 0;
function check(value, label) { assert(value, label); passed++; }
const host = 'auth.openai.com';
const script = fs.readFileSync('.checks/fill-openai.js', 'utf8');
class Input {
    constructor(type, name, autocomplete = '', maxLength = -1) {
        Object.assign(this, { type, name, id: name, autocomplete, maxLength, dataset: {}, disabled: false, readOnly: false, events: [], _value: '' });
    }
    get value() { return this._value; }
    set value(v) { this._value = v; }
    getClientRects() { return this.hidden ? [] : [{}]; }
    dispatchEvent(event) { this.events.push(event.type); }
}
const account = new Input('email', 'email'), password = new Input('password', 'password'), otp = new Input('text', 'otp', 'one-time-code');
const inputs = [account, password, otp];
const frame = {}, context = { window: frame, top: frame, location: { protocol: 'https:', port: '', hostname: host }, document: { body: { innerText: 'Enter a code from your authenticator app' }, querySelectorAll: () => inputs }, HTMLInputElement: Input, Event: class { constructor(type) { this.type = type; } } };
vm.createContext(context);
const run = (code = script) => vm.runInContext(code, context);
check(run() === true && account.value === 'alice@example.com', `email filled`);
check(password.value === String.raw` Synthetic\"Password `, `password preserves whitespace and escaping`);
check(otp.value === '123456', `authenticator OTP filled`);
otp.type = 'password'; otp.value = ''; run(); check(otp.value === '123456', `masked OTP never receives account password`); otp.type = 'text';
check(account.events.join(',') === 'input,change' && password.events.join(',') === 'input,change', `reactive form events`);
run(script.replace('123456', '654321'));
check(otp.value === '654321', `generated OTP refreshes at rollover`);
otp.value = 'manual'; run(); check(otp.value === 'manual', `user-edited OTP retained`);
account.value = 'other@example.com'; password.value = 'user edit'; run();
check(account.value === 'other@example.com' && password.value === 'user edit', `existing account/password untouched`);
otp.value = ''; context.document.body.innerText = 'We sent an email code'; run(); check(otp.value === '', `email challenge never receives TOTP`);
otp.type = 'password'; otp.autocomplete = 'section-login one-time-code'; otp.name = otp.id = 'verification';
run(); check(otp.value === '', `masked email code never receives password`);
context.document.body.innerText = 'Authenticator or SMS code';
run(); check(otp.value === '', `SMS challenge never receives TOTP or password`);
otp.autocomplete = ''; otp.name = otp.id = 'smsVerification';
context.document.body.innerText = 'Authenticator app code';
run(); check(otp.value === '', `explicit masked SMS field is excluded even on a mixed page`);
otp.type = 'text'; otp.autocomplete = 'one-time-code';
otp.name = otp.id = 'otp'; account.value = password.value = '';
run(script.replace('"123456"', '""'));
check(account.value === 'alice@example.com' && password.value === String.raw` Synthetic\"Password ` && otp.value === '',
    `a password-only record fills credentials and leaves authenticator input empty`);
context.document.body.innerText = 'Authenticator app code';
for (const origin of [{ protocol: 'http:' }, { hostname: host + '.evil.invalid' }, { port: '8443' }, { hostname: 'accounts.google.com' }]) {
    const before = { ...context.location }; Object.assign(context.location, origin); account.value = ''; password.value = ''; otp.value = '';
    check(run() === false && inputs.every(e => !e.value), `untrusted origin blocked`); Object.assign(context.location, before);
}
context.top = {}; check(run() === false, `cross-frame injection blocked`); context.top = frame;
inputs.splice(0, inputs.length, new Input('email', 'email'), new Input('password', 'password', 'new-password'));
inputs[0].disabled = true; run(); check(inputs.every(e => !e.value), `disabled fields and signup passwords ignored`);
inputs[0].disabled = false; inputs[0].hidden = true; run(); check(!inputs[0].value, `hidden fields ignored`);
inputs.splice(0, inputs.length, ...Array.from({ length: 6 }, (_, i) => new Input('text', `code-${i}`, '', 1)));
run(); check(inputs.map(e => e.value).join('') === '123456', `split OTP digits`);
run(script.replace('123456', '654321')); check(inputs.map(e => e.value).join('') === '654321', `split OTP rollover`);
context.document.body.innerText = 'Authenticator or email code'; inputs.forEach(e => e.value = ''); run();
check(inputs.every(e => !e.value), `ambiguous email challenge retained for user`);
console.log(`PASS: ${passed} browser filling checks; origins, exact password, rollover, user edits, email, SMS and authenticator challenges.`);
