Feature: JS helpers in files and doc strings

  # Each scenario reads the same .js helpers, three ways (read, call read and karate.call),
  # and runs the same JS doc strings, as a suite that keeps its utilities in .js files does.
  # The sources never change during the run, so what is measured is the cost of evaluating
  # them, parsing included.
  #
  # Scenario count comes from the harness so the same feature can be run at several scales.

  Scenario Outline: js helpers scenario <i>
    * def makeOrder = read('classpath:workload/js-helpers/order.js')
    * def totals = read('classpath:workload/js-helpers/totals.js')
    * def order = makeOrder(<i>)
    * def summary = call read('classpath:workload/js-helpers/summary.js') order
    * def total = karate.call('classpath:workload/js-helpers/totals.js', order)
    * def describe =
    """
    function(o, t) {
      var lines = [];
      for (var i = 0; i < o.items.length; i++) {
        var item = o.items[i];
        lines.push(item.sku + ' x' + item.quantity + ' @ ' + item.price);
      }
      lines.push('total ' + t.total);
      return lines.join('\n');
    }
    """
    * def text = describe(order, total)
    * eval
    """
    var check = totals(order);
    if (check.total != total.total) {
      karate.fail('totals differ: ' + check.total + ' vs ' + total.total);
    }
    """
    * def tiers =
    """
    function(o) {
      return o.customer.tier == 'gold' ? ['gold', 'discount'] : ['silver'];
    }
    """
    * match summary.lines == 5
    * match tiers(order) contains order.customer.tier
    * match text contains 'total '

    Examples:
      | karate.mapWithKey(karate.range(0, parseInt(karate.properties['profiling.scenarios']) - 1), 'i') |
