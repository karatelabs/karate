function(order) {
  var skus = order.items.map(function(item) { return item.sku });
  return {
    id: order.id,
    customer: order.customer.id,
    lines: order.items.length,
    skus: skus.join(',')
  };
}
