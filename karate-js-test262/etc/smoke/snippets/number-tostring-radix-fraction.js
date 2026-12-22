if ((12.5).toString(16) !== 'c.8') throw new Error('12.5 hex: ' + (12.5).toString(16));
if ((0.5).toString(2) !== '0.1') throw new Error('0.5 binary');
if ((-255.5).toString(16) !== '-ff.8') throw new Error('-255.5 hex');
if ((255).toString(16) !== 'ff') throw new Error('integer hex');
