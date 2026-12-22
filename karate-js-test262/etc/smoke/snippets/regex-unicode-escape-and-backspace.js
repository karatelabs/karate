if (!/\u{61}/u.test('a')) throw new Error('\\u{61} with u flag');
if (!/^\u{1F600}$/u.test('😀')) throw new Error('astral \\u{} with u flag');
if (!/[\b]/.test('\b') || /[\b]/.test('b')) throw new Error('[\\b] is backspace');
