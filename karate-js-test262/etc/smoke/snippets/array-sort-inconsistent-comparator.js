const rows = [];
for (let i = 0; i < 1000; i++) rows.push({ x: (i * 15838) % 50 });
rows.sort((a, b) => a.x > b.x ? 1 : -1);
for (let i = 1; i < rows.length; i++) if (rows[i - 1].x > rows[i].x) throw new Error('not sorted at ' + i);
const shuffled = Array.from({ length: 1000 }, (_, i) => i).sort(() => Math.random() - 0.5);
if (shuffled.length !== 1000) throw new Error('random comparator');
