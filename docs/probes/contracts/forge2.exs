alias Zkfol.{Statement, Pipeline, Lay, Uair, Interpretation, Prover}
Code.require_file(System.fetch_env!("OUT") <> "/vest_rule.exs")
{rule, public, args} = VestProbe.honest()
{:ok, st, _} = Pipeline.run(Pipeline.default(), %Statement{rels: [rule], args: args})
w = Statement.witness(st)
try_it = fn label, uair, edits ->
  forged = Enum.reduce(edits, uair, fn {row, value}, u ->
    col = Enum.find_index(u.rows, &(&1 == row))
    %{u | columns: List.replace_at(u.columns, col, List.duplicate(value, length(hd(u.columns))))}
  end)
  verdict = case Prover.prove_uair(forged, name: :forged, timeout: :infinity) do
    {:ok, _, _} -> "PROVED"
    {:error, {reason, _}} -> to_string(reason)
  end
  IO.puts("#{label}: #{verdict}")
end
{:ok, claims} = Lay.claims(Statement.lay(st), public)
row = fn name -> claims |> Enum.find(&(elem(&1, 0) == name)) |> elem(1) end
{:ok, with_claims} = Uair.emit(Statement.pred(st), w, claims, 1)
{:ok, no_claims} = Uair.emit(Statement.pred(st), w, [], 1)
IO.inspect({with_claims.num_public, no_claims.num_public}, label: "num_public with claims / without")
v2 = row.("vest.v2"); inr = row.("in"); h = row.("vest.h")
try_it.("claims; remainder short by 1 ERG, presence left at 1", with_claims, [{v2, 4_749_000_000_000}])
try_it.("claims; remainder short by 1 ERG, presence set to 0", with_claims, [{v2, 4_749_000_000_000}, {inr, 0}])
try_it.("claims; remainder 1 nanoERG, height 0, presence 0", with_claims, [{v2, 1}, {h, 0}, {inr, 0}])
try_it.("no claims (all witness); remainder short, presence left at 1", no_claims, [{v2, 4_749_000_000_000}])
try_it.("no claims (all witness); remainder short, presence set to 0", no_claims, [{v2, 4_749_000_000_000}, {inr, 0}])
