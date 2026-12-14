alias Zkfol.{Statement, Pipeline, Lay, Uair, Interpretation}
alias Zkfol.Uair.Wire
out = System.fetch_env!("OUT")

# Parameters fixed by the rule: at most `cap` nanoERG per `period` blocks.
cap = 1_000_000_000
period = 720

defmodule VestRules do
  use Zkfol.Lang
  def vest(cap, period) do
  rel :vest do
    vest(h, next, v, v2, next2, paid) do
      h >= next
      v = v2 + paid
      paid > 0
      paid <= ^cap
      next2 = next + ^period
    end
  end
  end
end
vest = VestRules.vest(cap, period)

run = fn args ->
  {:ok, st, _} = Pipeline.run(Pipeline.default(), %Statement{rels: [vest], args: args})
  {:ok, claims} = Lay.claims(Statement.lay(st), [:h, :next, :v, :v2, :next2])
  {st, claims}
end

{st, claims} = run.([1000, 900, 5_000_000_000, 4_000_000_000, 1620, 1_000_000_000])
IO.inspect(claims, label: "claims")
w = Statement.witness(st)
IO.inspect({Interpretation.arity(w), Interpretation.len(w)}, label: "witness rows x len")
IO.inspect(Interpretation.rows(w), label: "witness", charlists: :as_lists)
{:ok, uair} = Uair.emit(Statement.pred(st), w, claims, Interpretation.len(w))
IO.inspect({uair.num_public, length(uair.columns), Uair.num_vars(uair), length(uair.program)}, label: "num_public, cols, num_vars, ops")
IO.inspect(uair.rows, label: "rows")
IO.inspect(uair.word_lookups, label: "word lookups")
IO.inspect(Enum.take(uair.columns, uair.num_public), label: "public columns", charlists: :as_lists)
defl = fn bin -> z = :zlib.open(); :zlib.deflateInit(z, 9, :deflated, -15, 9, :default); o = IO.iodata_to_binary(:zlib.deflate(z, bin, :finish)); :zlib.close(z); byte_size(o) end
{:ok, sp} = Zkfol.Spend.build(Statement.pred(st), w, claims: claims, len: 1)
IO.inspect({sp.num_cols, uair.num_public, byte_size(sp.statement), byte_size(sp.proof), defl.(sp.proof), sp.prove_ms, sp.verify_ms}, label: "narrow: cols, public, stmt, proof, deflated, prove_ms, verify_ms")
{:ok, sp0} = Zkfol.Spend.build(Statement.pred(st), w, claims: [], len: 1)
IO.inspect({sp0.num_cols, byte_size(sp0.statement), byte_size(sp0.proof), defl.(sp0.proof)}, label: "narrow, nothing public: cols, stmt, proof, deflated")
