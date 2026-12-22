const re = /o/g;
'foo'.replace(re, '0');
if (re.lastIndex !== 0) throw new Error('lastIndex after global replace: ' + re.lastIndex);
if (!re.test('o')) throw new Error('test after global replace');
