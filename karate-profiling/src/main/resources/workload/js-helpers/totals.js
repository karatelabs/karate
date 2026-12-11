function(order) {
  var subtotal = 0;
  var count = 0;
  for (var i = 0; i < order.items.length; i++) {
    var item = order.items[i];
    subtotal += item.quantity * item.price;
    count += item.quantity;
  }
  var discount = order.customer.tier == 'gold' ? subtotal * 0.1 : 0;
  return { count: count, subtotal: subtotal, discount: discount, total: subtotal - discount };
}
