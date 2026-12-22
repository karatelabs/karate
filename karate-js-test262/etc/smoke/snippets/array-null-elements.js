const r = [null, 1].reverse();
if (r[1] !== null) throw new Error('reverse keeps null: ' + r[1]);
if (JSON.stringify([3, null, 1, undefined].sort()) !== '[1,3,null,null]') throw new Error('sort null as "null", undefined last');
if ([3, null, 1, undefined].sort()[3] !== undefined) throw new Error('undefined sorts last');
if ([null, 2].shift() !== null) throw new Error('shift null');
