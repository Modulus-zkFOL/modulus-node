# An escrow whose timeout register sits at the edge of the cells a statement declares.
#
# Run from a zkFOL checkout that has the escrow, after `MIX_ENV=test mix compile`:
#
#   OUT=<dir> MIX_ENV=test mix run <node>/docs/probes/contracts/wide_escrow.exs
#
# Five settlements of the box the node's `EscrowSpec` builds: the arbiter's release
# with the timeout at 2^62 - 1, at 2^62 and at 2^63 - 1, and the buyer's take-back
# with the height and the timeout at 2^62 and at 2^63 - 1. For each one that is
# built, the statement and the proof are written to OUT as <name>.stmt and
# <name>.proof, for `pairs.py` to put to a verifier library.
#
# On the compiler as it is, the first is built and the other four are refused by
# the value that does not fit: docs/contracts-design.md section 3.2.
#
# In a scratch copy with one constant changed, `@i64_bound` in lib/zkfol/zinc_plus.ex
# raised from `Integer.pow(2, 62)` to `Integer.pow(2, 63)`, all five are built at the
# plain backend, and the unmodified library answers 1 to each. That is what shows a
# box with such a register is not lost, and it is not a suggestion to raise the
# bound: a rule that adds two such numbers has not been tried.
alias Examples.EContract, as: E
alias Zkfol.{Contract, Pipeline, Refusal, Statement}

out = System.fetch_env!("OUT")

words = fn hex -> for <<word::32 <- Base.decode16!(hex)>>, do: word end
seller = words.("58AE754290F345EC57867441C69045725A019A75B681DDB91C0126BF5B33F034")
buyer = words.("0F6B39A5B637A8403F03714361C319298C406D2100ED836F413CD9E4C98A996E")
{edge, top} = {Integer.pow(2, 62), Integer.pow(2, 63) - 1}

cases = [
  {"release-under", [:arbiter], seller, 990, edge - 1},
  {"release-at", [:arbiter], seller, 990, edge},
  {"release-top", [:arbiter], seller, 990, top},
  {"reclaim-at", [:buyer], buyer, edge, edge},
  {"reclaim-top", [:buyer], buyer, top, top}
]

for {name, signers, paid, height, timeout} <- cases do
  context = E.settling(signers, paid, height, timeout)

  said =
    with {:ok, statement, _trace} <-
           Pipeline.run(Pipeline.default(), %Statement{rels: [E.escrow()], args: context}),
         {:ok, spend} <- Contract.build(statement, E.escrow_bindings()) do
      File.write!(Path.join(out, name <> ".stmt"), spend.statement)
      File.write!(Path.join(out, name <> ".proof"), spend.proof)
      "built at #{spend.backend}, proof #{byte_size(spend.proof)} B"
    else
      {:error, refusal} -> "refused: " <> Refusal.message(refusal)
      {:error, _pass, refusal, _trace} -> "no derivation: " <> Refusal.message(refusal)
    end

  IO.puts("#{name}: #{said}")
end
