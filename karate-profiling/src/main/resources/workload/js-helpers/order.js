function(n) {
  var items = [];
  for (var i = 0; i < 5; i++) {
    items.push({
      sku: 'sku-' + n + '-' + i,
      quantity: (n + i) % 3 + 1,
      price: 10 + i * 2.5
    });
  }
  return {
    id: 'order-' + n,
    customer: { id: 'customer-' + (n % 7), tier: n % 2 == 0 ? 'gold' : 'silver' },
    items: items
  };
}
