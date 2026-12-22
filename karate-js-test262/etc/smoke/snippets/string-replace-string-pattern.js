if ('a-b-c'.replace('-', '+') !== 'a+b-c') throw new Error('replace string replaces first only');
if ('abc'.replace('b', '[$&]') !== 'a[b]c') throw new Error('replace $&');
if ('price: 5'.replace('5', '$$5') !== 'price: $5') throw new Error('replace $$');
if ('a-b-c'.replaceAll('-', '$$') !== 'a$b$c') throw new Error('replaceAll $$');
if ('ab'.replaceAll('', '.') !== '.a.b.') throw new Error('replaceAll empty search');
