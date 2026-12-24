Feature: fuzzy match markers

  # Each scenario checks one order the way an API suite checks a response: a schema-like
  # match with #? markers, match each over its items, single fields and one XML document.
  # Every marker and every actual-side expression is the same text in every scenario.
  #
  # Scenario count comes from the harness so the same feature can be run at several scales.

  Scenario Outline: fuzzy markers scenario <i>
    * def n = i
    * def isValid = function(s) { return s != null && s.length > 3 }
    * def items = karate.repeat(5, function(k) { return { sku: 'sku-' + n + '-' + k, quantity: k % 3 + 1, price: 10 + k * 2.5 } })
    * def order = { id: '#("order-" + n)', total: '#(n + 10.5)', customer: { id: '#("customer-" + n % 7)', tier: '#(n % 2 == 0 ? "gold" : "silver")' }, items: '#(items)' }
    * match order == { id: '#? _.startsWith("order-")', total: '#? _ > 0', customer: { id: '#? isValid(_)', tier: '#? _ == "gold" || _ == "silver"' }, items: '#[5]' }
    * match each order.items == { sku: '#? isValid(_)', quantity: '#? _ >= 1 && _ <= 3', price: '#? _ > 0' }
    * match order.customer.tier == '#? _ == "gold" || _ == "silver"'
    * match order.items[0].price == '#? _ >= 10'
    * match order.total == '#? _ > n'
    * def doc = <order><id>#(order.id)</id><total>#(order.total)</total></order>
    * match doc.order.id == '#? _.startsWith("order-")'

    Examples:
      | karate.mapWithKey(karate.range(0, parseInt(karate.properties['profiling.scenarios']) - 1), 'i') |
