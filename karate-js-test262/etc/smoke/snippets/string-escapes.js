if ('\d\/\-' !== 'd/-') throw new Error('non-escape character drops the backslash: ' + '\d\/\-');
if ('a\
b' !== 'ab') throw new Error('line continuation');
if ('\x41\u0042\u{43}\0'.length !== 4 || '\x41\u0042\u{43}' !== 'ABC') throw new Error('hex / unicode escapes');
if (`\`\${x}` !== '`${x}') throw new Error('template backtick and dollar escapes');
if (String.raw`\d\n` !== '\\d\\n') throw new Error('raw keeps escapes: ' + String.raw`\d\n`);
if (!/^\d+\/\d+$/.test('3/4')) throw new Error('regex literal source is verbatim');
if (!new RegExp('^\\d+$').test('42')) throw new Error('doubled backslash reaches RegExp');
let threw = false;
try { eval("'\\x4'"); } catch (e) { threw = true; }
if (!threw) throw new Error('malformed hex escape is a SyntaxError');
