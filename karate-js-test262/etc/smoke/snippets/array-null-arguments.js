if ([1, 2].join(null) !== '1null2') throw new Error('join(null)');
if ([1, 2].join(undefined) !== '1,2') throw new Error('join(undefined)');
if ([1, 2].fill(0, 0, null).join(',') !== '1,2') throw new Error('fill end null is 0');
if ([1, 2].slice(0, null).length !== 0) throw new Error('slice end null is 0');
