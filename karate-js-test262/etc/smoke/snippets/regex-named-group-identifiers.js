const m = 'user=42'.match(/(?<field_name>\w+)=(?<user_id>\d+)/);
if (m.groups.user_id !== '42' || m.groups.field_name !== 'user') throw new Error('groups with _');
if (!/(?<ch_1>.)\k<ch_1>/.test('aa')) throw new Error('backreference with _');
if ('x-42'.replace(/(?<a_b>\w)-(?<$n>\d+)/, '$<$n>:$<a_b>') !== '42:x') throw new Error('$<name> with _ and $');
